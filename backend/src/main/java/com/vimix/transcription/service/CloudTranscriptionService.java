package com.vimix.transcription.service;

import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.transcription.mapper.TranscriptionMapper;
import com.vimix.transcription.model.TranscriptionModels.RequestRow;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 显式执行阶段的云转写；报价与缓存读取不触发供应商请求。 */
@Service
public class CloudTranscriptionService {
    public record Quote(long modelId, String modelVersion, String displayName, long priceVersionId,
            long unitPriceMicro, int maxDurationSeconds) { }
    private record Configuration(ModelRow model, Instant connectionVersion) { }
    private static final Logger log = LoggerFactory.getLogger(CloudTranscriptionService.class);
    private final ModelCatalogService catalog;
    private final TranscriptionMapper mapper;
    private final TranscriptionLedger ledger;
    private final SecretResolver secrets;
    private final AudioPreparationService audio;
    private final OpenAiTranscriptionClient client;
    private final JsonMapper json;

    public CloudTranscriptionService(ModelCatalogService catalog, TranscriptionMapper mapper, TranscriptionLedger ledger,
            SecretResolver secrets, AudioPreparationService audio, OpenAiTranscriptionClient client, JsonMapper json) {
        this.catalog = catalog; this.mapper = mapper; this.ledger = ledger; this.secrets = secrets;
        this.audio = audio; this.client = client; this.json = json;
    }

    /** 已选择或由平台初始化的已部署本机 Whisper 返回 null；显式云端选择不会被替换。 */
    public Quote quote(long userId) {
        var preference = catalog.preferences(userId).get(Kind.TRANSCRIPTION.name());
        if (preference == null) throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE,
                "请先在设置中选择语音转写模型或本机 Whisper");
        if (preference.modelConfigId() == null) return null;
        return quote(catalog.resolve(userId, Kind.TRANSCRIPTION, null));
    }

    public Transcript transcribe(long userId, long objectId, Path media, Long durationMs, Quote expected) {
        Resolved resolved = catalog.resolve(userId, Kind.TRANSCRIPTION, expected.modelId());
        Quote current = quote(resolved);
        if (!current.equals(expected)) throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,
                "转写模型或价格已变化，请重新确认");
        if (durationMs == null || durationMs <= 0) return unavailable("无法确认音频时长，未调用云转写、未扣积分");
        if (durationMs > (long) current.maxDurationSeconds() * 1000) {
            return unavailable("音频超过当前转写模型 " + current.maxDurationSeconds() + " 秒上限，未扣积分");
        }
        String cacheKey = cacheKey(objectId, current.modelVersion());
        var existing = mapper.find(userId, cacheKey);
        if (existing.isPresent() && "COMPLETED".equals(existing.get().status())) return result(existing.get());
        if (existing.isPresent() && "UNKNOWN".equals(existing.get().status()) && !ledger.retryAllowed(existing.get())) {
            return result(existing.get());
        }
        Path wav = null;
        try {
            wav = audio.extract(media);
            if (Files.size(wav) > AudioPreparationService.MAX_WAV_BYTES) {
                return unavailable("提取后的音频超过 25 MiB，未调用云转写、未扣积分");
            }
            var credentials = secrets.forModel(resolved.model());
            var claim = ledger.claim(userId, objectId, cacheKey, resolved);
            if (!claim.send()) return result(claim.row());
            var response = client.transcribe(credentials, resolved.model().modelId(), wav, claim.row().requestId());
            try {
                switch (response.status()) {
                    case COMPLETED -> { ledger.complete(claim.row(), response.transcript()); return response.transcript(); }
                    case REJECTED -> { ledger.rejected(claim.row(), response.note()); return unavailable(response.note()); }
                    case UNKNOWN -> { return unavailable(response.note()); }
                    default -> throw new IllegalStateException("未知转写状态");
                }
            } catch (RuntimeException ex) {
                log.warn("转写结果提交失败 request={} type={}", claim.row().requestId(), ex.getClass().getSimpleName());
                return unavailable(OpenAiTranscriptionClient.UNKNOWN_NOTE);
            }
        } catch (IOException ex) {
            log.warn("转写音轨准备失败 object={} type={}", objectId, ex.getClass().getSimpleName());
            return unavailable("音轨提取失败，未调用云转写、未扣积分");
        } finally {
            if (wav != null) {
                try { Files.deleteIfExists(wav); }
                catch (IOException ex) { log.warn("转写临时音轨清理失败 object={}", objectId); }
            }
        }
    }

    /** 最新已持久化状态；调用方须先校验媒体属于当前用户。不触发解析、转写或计费。 */
    public Transcript cached(long userId, long objectId) {
        return mapper.latest(userId, objectId).map(this::result).orElse(null);
    }

    public boolean cached(long userId, long objectId, Quote quote) {
        return mapper.find(userId, cacheKey(objectId, quote.modelVersion()))
                .filter(row -> "COMPLETED".equals(row.status())).isPresent();
    }

    private Quote quote(Resolved resolved) {
        ModelRow model = resolved.model();
        if (!"openai-transcription".equals(model.protocol())) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "转写模型需要 OpenAI 兼容转写协议");
        }
        Instant connectionVersion = model.connectionId() == null ? null : mapper.connectionVersion(model.connectionId())
                .orElseThrow(() -> new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "转写接口不存在"));
        String version = digest(json.writeValueAsString(new Configuration(model, connectionVersion)));
        int maxSeconds = model.maxDurationSeconds() == null ? 600 : model.maxDurationSeconds();
        if (maxSeconds < 1 || maxSeconds > 900) throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "转写时长配置无效");
        return new Quote(model.id(), version, model.displayName(), resolved.price().id(), resolved.price().unitPriceMicro(), maxSeconds);
    }

    private Transcript result(RequestRow row) {
        if ("COMPLETED".equals(row.status())) return json.readValue(row.resultJson(), Transcript.class);
        return unavailable("UNKNOWN".equals(row.status()) ? OpenAiTranscriptionClient.UNKNOWN_NOTE
                : row.note() == null ? "转写尚未完成" : row.note());
    }

    private static String cacheKey(long objectId, String version) { return digest("asr-v1:" + objectId + ":" + version); }
    private static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static Transcript unavailable(String note) { return new Transcript(false, null, List.of(), note); }
}
