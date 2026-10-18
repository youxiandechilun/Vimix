package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationService.TaskCard;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 合成：只拼接用户明确选定、仍有效的镜头候选（受控 FFmpeg，固定参数），不调用模型、不扣积分、不加水印。
 * 缺镜头时拒绝并列出缺项，不无提示输出不完整成片。
 */
@Service
public class ComposeService {

    public record MissingShots(List<Integer> shotNos) {
    }

    private final PlanService plans;
    private final CandidateService candidates;
    private final TaskMapper tasks;
    private final ProjectMapper projectMapper;
    private final StorageService storage;
    private final VimixProperties properties;
    private final Executor executor;
    private final JsonMapper json;
    private final Clock clock;

    public ComposeService(PlanService plans, CandidateService candidates, TaskMapper tasks, ProjectMapper projectMapper,
            StorageService storage, VimixProperties properties, @Qualifier("jobExecutor") Executor executor,
            JsonMapper json, Clock clock) {
        this.plans = plans;
        this.candidates = candidates;
        this.tasks = tasks;
        this.projectMapper = projectMapper;
        this.storage = storage;
        this.properties = properties;
        this.executor = executor;
        this.json = json;
        this.clock = clock;
    }

    public TaskRow compose(long userId, long projectId, String idempotencyKey) {
        String key = "compose:" + projectId + ":" + idempotencyKey;
        var existing = tasks.findByKey(userId, key);
        if (existing.isPresent()) {
            return existing.get();
        }
        PlanRow plan = plans.versions(userId, projectId).stream().filter(p -> "CONFIRMED".equals(p.status())).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "还没有已确认的方案"));
        List<ShotRow> shots = plans.detail(userId, plan.id()).shots();
        Map<Integer, CandidateRow> chosen = candidates.selectedForCompose(projectId).stream()
                .collect(Collectors.toMap(CandidateRow::shotNo, Function.identity(), (a, b) -> b));
        List<Integer> missing = shots.stream().map(ShotRow::shotNo).filter(n -> !chosen.containsKey(n)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "以下镜头尚未选定视频：" + missing, new MissingShots(missing));
        }
        List<CandidateRow> ordered = shots.stream().map(s -> chosen.get(s.shotNo())).toList();
        Instant now = clock.instant();
        GeneratedId taskId = new GeneratedId();
        boolean isDev = ordered.stream().allMatch(CandidateRow::isDev);
        tasks.insert(taskId, new TaskRow(0, userId, projectId, null, "COMPOSE", "RUNNING", key, plan.id(), null, null, null,
                null, 0, 1, null, null, null, null, isDev, now, now), now);
        GeneratedId message = new GeneratedId();
        projectMapper.insertMessage(message, projectId, "AGENT", "TASK", "正在合成成片（不调用模型、不扣积分）。",
                json.writeValueAsString(new TaskCard(taskId.value())), null, "DONE", now);
        tasks.link(taskId.value(), message.value(), null, null, null, now);
        executor.execute(() -> run(userId, projectId, taskId.value(), ordered, isDev));
        return tasks.find(taskId.value()).orElseThrow();
    }

    private void run(long userId, long projectId, long taskId, List<CandidateRow> ordered, boolean isDev) {
        Path dir = properties.dataPath().resolve("temporary").resolve("compose").resolve(String.valueOf(taskId));
        try {
            Files.createDirectories(dir);
            List<String> cmd = new ArrayList<>(List.of(properties.ffmpegTool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"));
            StringBuilder filter = new StringBuilder();
            for (int i = 0; i < ordered.size(); i++) {
                cmd.addAll(List.of("-i", storage.path(storage.object(ordered.get(i).objectId())).toString()));
                filter.append('[').append(i).append(":v]scale=720:1280:force_original_aspect_ratio=decrease,")
                        .append("pad=720:1280:(ow-iw)/2:(oh-ih)/2,fps=30,format=yuv420p,setsar=1[v").append(i).append("];");
            }
            for (int i = 0; i < ordered.size(); i++) {
                filter.append("[v").append(i).append(']');
            }
            filter.append("concat=n=").append(ordered.size()).append(":v=1:a=0[out]");
            Path out = dir.resolve("composed.mp4");
            cmd.addAll(List.of("-filter_complex", filter.toString(), "-map", "[out]", "-c:v", "libx264", "-movflags",
                    "+faststart", out.toString()));
            Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(600, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("FFmpeg 合成失败 " + log.substring(0, Math.min(log.length(), 200)));
            }
            ObjectRow object;
            try (InputStream in = Files.newInputStream(out)) {
                object = storage.commit(userId, Scope.TEMPORARY, storage.stage(in, 4L * 1024 * 1024 * 1024));
            }
            candidates.addComposed(userId, projectId, taskId, object, isDev);
            tasks.updateProgress(taskId, 1, 1, clock.instant());
            tasks.updateStatus(taskId, "SUCCEEDED", null, null, clock.instant());
        } catch (IOException | RuntimeException ex) {
            tasks.updateStatus(taskId, "FAILED", "COMPOSE_FAILED", "合成失败，可重新合成；不会重新生成镜头", clock.instant());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            tasks.updateStatus(taskId, "FAILED", "COMPOSE_FAILED", "合成被中断", clock.instant());
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (IOException ignored) {
                // 临时目录清理失败不影响结果
            }
        }
    }
}
