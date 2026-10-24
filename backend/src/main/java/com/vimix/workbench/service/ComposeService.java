package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.asset.service.AssetService;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 合成：只拼接用户明确选定、仍有效的镜头候选（受控 FFmpeg，固定参数），不调用模型、不扣积分、不加水印。
 * 缺镜头时拒绝并列出缺项，不无提示输出不完整成片。音轨保留各镜原声，并叠加元素画布里替换的口播／背景音乐；
 * 方案中的每镜字幕烧录进画面（见 ComposeCommand）。
 */
@Service
public class ComposeService {

    public record MissingShots(List<Integer> shotNos) {
    }

    private static final Logger log = LoggerFactory.getLogger(ComposeService.class);

    private final PlanService plans;
    private final CandidateService candidates;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final ProjectMapper projectMapper;
    private final StorageService storage;
    private final VimixProperties properties;
    private final Executor executor;
    private final JsonMapper json;
    private final Clock clock;
    private final ElementBindingMapper bindings;
    private final AssetService assets;

    public ComposeService(PlanService plans, CandidateService candidates, TaskMapper tasks, ProjectMapper projectMapper,
            StorageService storage, VimixProperties properties, @Qualifier("jobExecutor") Executor executor,
            JsonMapper json, Clock clock, ElementBindingMapper bindings, AssetService assets,
            TaskCreationService taskCreation) {
        this.bindings = bindings;
        this.assets = assets;
        this.plans = plans;
        this.candidates = candidates;
        this.tasks = tasks;
        this.taskCreation = taskCreation;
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
        taskCreation.create(taskId, new TaskRow(0, userId, projectId, null, "COMPOSE", "RUNNING", key, plan.id(), null, null, null,
                null, 0, 1, null, null, null, null, isDev, now, now), now);
        GeneratedId message = new GeneratedId();
        projectMapper.insertMessage(message, projectId, "AGENT", "TASK", "正在合成成片（不调用模型、不扣积分）。",
                json.writeValueAsString(new TaskCard(taskId.value())), null, "DONE", now);
        tasks.link(taskId.value(), message.value(), null, null, null, now);
        executor.execute(() -> run(userId, projectId, taskId.value(), ordered, shots, isDev));
        return tasks.find(taskId.value()).orElseThrow();
    }

    private void run(long userId, long projectId, long taskId, List<CandidateRow> ordered, List<ShotRow> shots,
            boolean isDev) {
        Path dir = properties.dataPath().resolve("temporary").resolve("compose").resolve(String.valueOf(taskId));
        try {
            Files.createDirectories(dir);
            List<ComposeCommand.Clip> clips = new ArrayList<>();
            for (int i = 0; i < ordered.size(); i++) {
                Path file = storage.path(storage.object(ordered.get(i).objectId()));
                ShotRow shot = shots.get(i);
                String subtitle = ComposeCommand.subtitleText(shot.subtitle(), shot.copyText());
                clips.add(new ComposeCommand.Clip(file, duration(file, shot.durationMs() / 1000.0), hasAudio(file), subtitle));
            }
            if (ComposeCommand.hasSubtitles(clips)) {
                Files.writeString(dir.resolve(ComposeCommand.SUBTITLE_FILE), ComposeCommand.ass(clips), StandardCharsets.UTF_8);
            }
            Path out = dir.resolve("composed.mp4");
            List<String> cmd = ComposeCommand.build(properties.ffmpegTool("ffmpeg"), clips, soundtrack(userId, projectId), out);
            Process process = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(600, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("FFmpeg 合成失败 " + output.substring(0, Math.min(output.length(), 300)));
            }
            ObjectRow object;
            try (InputStream in = Files.newInputStream(out)) {
                object = storage.commit(userId, Scope.TEMPORARY, storage.stage(in, 4L * 1024 * 1024 * 1024));
            }
            candidates.addComposed(userId, projectId, taskId, object, isDev);
            tasks.updateProgress(taskId, 1, 1, clock.instant());
            tasks.updateStatus(taskId, "SUCCEEDED", null, null, clock.instant());
        } catch (IOException | RuntimeException ex) {
            log.warn("合成失败 task={}：{}", taskId, ex.getMessage());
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

    /**
     * 画布里的声音替换：口播／背景音乐用音频素材替换时混入成片；替换或去掉原音乐、换口播时，各镜原声压低为环境声。
     * 素材已删除时忽略该项。
     */
    private ComposeCommand.Soundtrack soundtrack(long userId, long projectId) {
        Path voice = null;
        Path music = null;
        boolean musicRemoved = false;
        for (ElementBindingRow b : bindings.list(projectId)) {
            if ("REMOVE".equals(b.action()) && "MUSIC".equals(b.elementType())) {
                musicRemoved = true;
            }
            if (!"REPLACE".equals(b.action()) || b.assetId() == null) {
                continue;
            }
            try {
                var asset = assets.get(userId, b.assetId());
                if (!"AUDIO".equals(asset.assetType()) || asset.objectId() == null) {
                    continue;
                }
                Path file = storage.path(storage.object(asset.objectId()));
                if ("VOICE".equals(b.elementType()) && voice == null) {
                    voice = file;
                } else if ("MUSIC".equals(b.elementType()) && music == null) {
                    music = file;
                }
            } catch (RuntimeException ex) {
                log.warn("画布音频素材不可用 project={} element={}", projectId, b.elementId());
            }
        }
        double clipVolume = voice != null || music != null ? 0.25 : musicRemoved ? 0.15 : 1.0;
        return new ComposeCommand.Soundtrack(voice, music, clipVolume);
    }

    private double duration(Path file, double fallback) {
        String out = probe(file, List.of("-show_entries", "format=duration"));
        try {
            double value = Double.parseDouble(out.trim());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException ex) {
            return fallback > 0 ? fallback : 1;
        }
    }

    private boolean hasAudio(Path file) {
        return !probe(file, List.of("-select_streams", "a", "-show_entries", "stream=index")).isBlank();
    }

    private String probe(Path file, List<String> args) {
        List<String> cmd = new ArrayList<>(List.of(properties.ffmpegTool("ffprobe"), "-v", "error"));
        cmd.addAll(args);
        cmd.addAll(List.of("-of", "csv=p=0", file.toString()));
        try {
            Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return process.waitFor(30, TimeUnit.SECONDS) ? out : "";
        } catch (IOException ex) {
            return "";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
}
