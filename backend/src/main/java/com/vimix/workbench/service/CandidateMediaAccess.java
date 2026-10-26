package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** 候选媒体的业务授权入口；不接受外部路径，失效候选不签发新的访问地址。 */
@Service
public class CandidateMediaAccess {
    public record Recovery(boolean canRestore, String reason) { }

    private final TaskMapper tasks;
    private final StorageService storage;
    private final WorkService works;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationContinuationMapper continuations;

    public CandidateMediaAccess(TaskMapper tasks, StorageService storage, WorkService works, Clock clock) {
        this.tasks = tasks;
        this.storage = storage;
        this.works = works;
        this.clock = clock;
    }

    /** 预览、生成和对话使用相同的归属、状态、期限与文件校验。 */
    public ObjectRow resolve(long userId, long candidateId) {
        CandidateRow c = tasks.candidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        if ("AVAILABLE".equals(c.status())) {
            requireUnexpired(c);
            return temporary(c);
        }
        if ("SAVED".equals(c.status())) {
            var work = works.savedFromCandidate(userId, savedSource(userId,candidateId))
                    .filter(w -> "PERMANENT".equals(w.status()) || ("ACTIVE".equals(w.status())
                            && w.expiresAt() != null && w.expiresAt().isAfter(clock.instant())))
                    .orElseThrow(() -> unavailable("已保存作品当前不可用于创作，请到作品库检查保留期限"));
            return checkedObject(c, work.objectId(), "PERSISTENT");
        }
        throw unavailable("DISCARDED".equals(c.status()) ? "请先找回这张候选结果" : "候选结果当前不可用");
    }

    /** 继续任务的已保存候选沿用原作品，不能伪造新的保存记录或延长作品期限。 */
    long savedSource(long userId,long candidateId) {
        long current=candidateId;
        if (continuations==null) return current;
        for (int n=0;n<64;n++) {
            var source=continuations.reusedSource(userId,current);
            if (source.isEmpty()) return current;
            current=source.get();
        }
        throw unavailable("原作品的复用关系过深，请从作品库重新选用");
    }

    /** 仅用于找回判定，不赋予丢弃结果正常预览或生成权限。 */
    public Recovery recovery(CandidateRow c) {
        if (!"DISCARDED".equals(c.status())) return new Recovery(false,
                "EXPIRED".equals(c.status()) ? "已超过候选保留期，无法找回" : null);
        try {
            requireUnexpired(c);
            temporary(c);
            return new Recovery(true, null);
        } catch (BusinessException ex) {
            return new Recovery(false, ex.getMessage());
        }
    }

    /** 返回空值代表当前状态或文件不允许预览；数据库等系统错误仍向上传播。 */
    public String previewUrl(CandidateRow c) {
        if (!"AVAILABLE".equals(c.status()) && !"SAVED".equals(c.status())) return null;
        try {
            return storage.signedUrl(resolve(c.userId(), c.id()).id());
        } catch (BusinessException ex) {
            return null;
        }
    }

    private void requireUnexpired(CandidateRow c) {
        if (!c.expiresAt().isAfter(clock.instant())) throw unavailable("已超过候选保留期，无法找回");
    }

    private ObjectRow temporary(CandidateRow c) { return checkedObject(c, c.objectId(), "TEMPORARY"); }

    private ObjectRow checkedObject(CandidateRow c, Long objectId, String scope) {
        if (objectId == null) throw unavailable("原始文件已清理或缺失，无法找回");
        ObjectRow object;
        try {
            object = storage.object(objectId);
        } catch (BusinessException ex) {
            if (ex.code() != ErrorCode.NOT_FOUND) throw ex;
            throw unavailable("原始文件已清理或缺失，无法找回");
        }
        if (object.ownerUserId() != c.userId() || !scope.equals(object.scope())
                || !object.kind().name().equals(c.kind())) throw unavailable("原始文件关联无效，无法找回");
        String key = object.storageKey();
        if (key == null || !key.startsWith(scope.toLowerCase(Locale.ROOT) + "/" + c.userId() + "/")
                || key.indexOf('\\') >= 0 || Arrays.stream(key.split("/")).anyMatch(s -> s.equals("..") || s.equals("."))) {
            throw unavailable("原始文件关联无效，无法找回");
        }
        if (!storage.exists(object)) throw unavailable("原始文件已清理或缺失，无法找回");
        return object;
    }

    private static BusinessException unavailable(String message) {
        return new BusinessException(ErrorCode.CANDIDATE_EXPIRED, message);
    }
}
