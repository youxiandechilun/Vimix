package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.model.ChatStreamModels.ChatFinished;
import com.vimix.workbench.model.ChatStreamModels.ChatSnapshot;
import com.vimix.workbench.model.ChatStreamModels.ChatSync;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 有界内存预览与 SSE 广播；慢读者使用独立虚拟线程，不阻塞宿主回调或业务事务。 */
@Component
public class ChatStreamHub implements AutoCloseable {
    private static final Duration RETENTION = Duration.ofMinutes(30);
    private static final int MAX_DRAFTS = 64;
    private static final int MAX_CONNECTIONS = 64;
    private static final int MAX_USER_CONNECTIONS = 8;
    private static final int MAX_PROJECT_FRAME_CHARS = 1_750_000;
    private record Frame(String name, Object data, Long messageId) { }
    private record UnitState(long userId, long projectId, long taskId, long messageId, long sequence,
            ChatSnapshot draft, int frameChars, Instant updatedAt, boolean finished) { }

    private final Clock clock;
    private final Map<String, UnitState> units = new HashMap<>();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();

    public ChatStreamHub(Clock clock) { this.clock = clock; }

    public synchronized SseEmitter subscribe(long userId, long projectId) {
        purge();
        if (clients.size() >= MAX_CONNECTIONS
                || clients.values().stream().filter(c -> c.userId == userId).count() >= MAX_USER_CONNECTIONS) {
            throw new BusinessException(ErrorCode.CONFLICT, "实时预览连接过多，请关闭多余窗口后重试");
        }
        var client = new Client(userId, projectId);
        clients.put(client.id, client);
        client.offer(new Frame("chat.sync", new ChatSync(projectId, snapshots(userId, projectId)), null));
        client.start();
        return client.emitter;
    }

    public synchronized void publish(String unitId, long userId, ChatSnapshot snapshot) {
        UnitState previous = units.get(unitId);
        if (previous != null && (previous.finished() || previous.sequence() >= snapshot.revision())) return;
        if (previous == null && units.values().stream().filter(s -> s.draft() != null).count() >= MAX_DRAFTS) {
            throw new BusinessException(ErrorCode.CONFLICT, "实时预览暂时繁忙，任务仍在继续执行");
        }
        int frameChars = frameChars(snapshot);
        long projectId = snapshot.projectId();
        long projectChars = units.entrySet().stream().filter(e -> !e.getKey().equals(unitId)
                && e.getValue().userId() == userId && e.getValue().projectId() == projectId)
                .mapToLong(e -> e.getValue().frameChars()).sum();
        if (projectChars + frameChars + 256 > MAX_PROJECT_FRAME_CHARS && snapshot.process() != null) {
            // A public storyboard preview must not make an otherwise valid text update fail.
            snapshot = new ChatSnapshot(snapshot.projectId(), snapshot.taskId(), snapshot.messageId(), snapshot.revision(),
                    snapshot.content(), snapshot.progressText(), null);
            frameChars = frameChars(snapshot);
        }
        if (projectChars + frameChars + 256 > MAX_PROJECT_FRAME_CHARS) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前会话的实时预览内容过多，任务仍在继续执行");
        }
        units.put(unitId, new UnitState(userId, snapshot.projectId(), snapshot.taskId(), snapshot.messageId(),
                snapshot.revision(), snapshot, frameChars, clock.instant(), false));
        broadcast(userId, snapshot.projectId(), new Frame("chat.snapshot", snapshot, snapshot.messageId()));
    }

    public synchronized void finish(String unitId, long userId, ChatFinished finished) {
        if (unitId != null) {
            UnitState previous = units.get(unitId);
            units.put(unitId, new UnitState(userId, finished.projectId(), finished.taskId(), finished.messageId(),
                    previous == null ? 0 : previous.sequence(), null, 0, clock.instant(), true));
        }
        broadcast(userId, finished.projectId(), new Frame("chat.finished", finished, finished.messageId()));
        // 终态只保留短小的序号标记以拒绝与提交同时到达的旧快照，不持有回复正文。
        while (units.size() > 512) {
            String oldest = units.entrySet().stream().filter(e -> e.getValue().finished())
                    .min(java.util.Comparator.comparing(e -> e.getValue().updatedAt())).map(Map.Entry::getKey).orElse(null);
            if (oldest == null) break;
            units.remove(oldest);
        }
    }

    private List<ChatSnapshot> snapshots(long userId, long projectId) {
        return units.values().stream().filter(s -> s.userId() == userId && s.projectId() == projectId && s.draft() != null)
                .map(UnitState::draft).sorted(java.util.Comparator.comparingLong(ChatSnapshot::messageId)).toList();
    }

    /** The latest accepted public preview, used only to persist text before publishing a terminal task. */
    public synchronized java.util.Optional<ChatSnapshot> current(String unitId, long userId) {
        UnitState value = units.get(unitId);
        return value == null || value.userId() != userId || value.finished()
                ? java.util.Optional.empty() : java.util.Optional.ofNullable(value.draft());
    }

    /** JSON 字符串转义后的保守长度；包含控制字符时也不突破客户端 2,000,000 字符帧边界。 */
    private static int jsonStringLength(String value) {
        int length = 2;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            length += c < 0x20 ? 6 : c == '"' || c == '\\' ? 2 : 1;
        }
        return length;
    }

    private static int frameChars(ChatSnapshot snapshot) {
        return jsonStringLength(snapshot.content()) + jsonStringLength(snapshot.progressText())
                + ChatProcessService.serializedChars(snapshot.process()) + 256;
    }

    private void broadcast(long userId, long projectId, Frame frame) {
        for (Client client : clients.values()) {
            if (client.userId == userId && client.projectId == projectId) client.offer(frame);
        }
    }

    @Scheduled(fixedDelay = 30_000L)
    public synchronized void purge() {
        Instant before = clock.instant().minus(RETENTION);
        units.entrySet().removeIf(e -> e.getValue().updatedAt().isBefore(before));
    }

    @Override @PreDestroy
    public void close() {
        for (Client client : clients.values()) client.close();
        synchronized (this) { units.clear(); }
    }

    private final class Client {
        private final String id = UUID.randomUUID().toString();
        private final long userId;
        private final long projectId;
        private final SseEmitter emitter = new SseEmitter(60_000L);
        private final ArrayBlockingQueue<Frame> pending = new ArrayBlockingQueue<>(8);
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile Thread writer;

        Client(long userId, long projectId) {
            this.userId = userId; this.projectId = projectId;
            emitter.onCompletion(this::close); emitter.onTimeout(this::close); emitter.onError(ignored -> close());
        }

        void start() { writer = Thread.ofVirtual().name("vimix-chat-sse-").start(this::write); }

        void offer(Frame frame) {
            if (closed.get()) return;
            if ("chat.snapshot".equals(frame.name())) pending.removeIf(old -> "chat.snapshot".equals(old.name())
                    && java.util.Objects.equals(old.messageId(), frame.messageId()));
            if (!pending.offer(frame)) close();
        }

        void write() {
            try {
                while (!closed.get()) {
                    Frame frame = pending.poll(10, TimeUnit.SECONDS);
                    if (frame == null) emitter.send(SseEmitter.event().name("heartbeat").data("{}", MediaType.APPLICATION_JSON));
                    else emitter.send(SseEmitter.event().name(frame.name()).data(frame.data(), MediaType.APPLICATION_JSON));
                }
            } catch (IOException | IllegalStateException ignored) {
                // 网络断开不记录正文；客户端重连后取完整草稿及正式消息。
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            finally { close(); }
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            clients.remove(id, this); pending.clear();
            Thread current = writer;
            if (current != null && current != Thread.currentThread()) current.interrupt();
            try { emitter.complete(); }
            catch (IllegalStateException ignored) { /* 容器已关闭该连接。 */ }
        }
    }
}
