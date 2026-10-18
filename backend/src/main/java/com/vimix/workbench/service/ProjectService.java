package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 创作项目（工作台会话）：按博主组织；两种主模式＋复刻快捷子模式。选择、切换与草稿保存不分析、不生成、不扣积分，
 * 也不延长任何临时内容期限。右侧资料须明确选用才进入当前创作。
 */
@Service
public class ProjectService {

    public enum Mode { SAME_STYLE, REFERENCE }

    public enum ReplaceMode { NONE, PERSON, PRODUCT, BOTH }

    public static final Set<String> SELECTION_TYPES = Set.of("REFERENCE", "ANALYSIS", "RULE", "ASSET", "PROFILE");

    public record Setup(Long creatorId, Mode mode, ReplaceMode replaceMode, String title, Long referenceVideoId,
            Long ruleVersionId) {
    }

    private final ProjectMapper mapper;
    private final CreatorService creators;
    private final ReferenceService references;
    private final Clock clock;

    public ProjectService(ProjectMapper mapper, CreatorService creators, ReferenceService references, Clock clock) {
        this.mapper = mapper;
        this.creators = creators;
        this.references = references;
        this.clock = clock;
    }

    public List<ProjectRow> list(long userId) {
        return mapper.list(userId);
    }

    public ProjectRow get(long userId, long id) {
        return mapper.find(userId, id).orElseThrow(BusinessException::notFound);
    }

    public List<SelectionRow> selections(long userId, long id) {
        get(userId, id);
        return mapper.selections(id);
    }

    public ProjectRow create(long userId, Setup setup) {
        validate(userId, setup);
        GeneratedId key = new GeneratedId();
        Instant now = clock.instant();
        mapper.insert(key, new ProjectRow(0, userId, setup.creatorId(), setup.mode().name(),
                (setup.replaceMode() == null ? ReplaceMode.NONE : setup.replaceMode()).name(), title(setup),
                "DRAFT", setup.referenceVideoId(), setup.ruleVersionId(), null, null, null, now, now), now);
        if (setup.referenceVideoId() != null) {
            mapper.addSelection(key.value(), "REFERENCE", setup.referenceVideoId(), now);
        }
        return get(userId, key.value());
    }

    /** 切换模式／来源：不适用的来源由客户端提示重选，服务端只保存明确提交的设置。 */
    public ProjectRow updateSetup(long userId, long id, Setup setup) {
        ProjectRow current = get(userId, id);
        validate(userId, setup);
        mapper.updateSetup(new ProjectRow(id, userId, setup.creatorId(), setup.mode().name(),
                (setup.replaceMode() == null ? ReplaceMode.NONE : setup.replaceMode()).name(),
                setup.title() == null || setup.title().isBlank() ? current.title() : title(setup), current.status(),
                setup.referenceVideoId(), setup.ruleVersionId(), current.draftText(), current.textModelId(),
                current.reasoningEffort(), current.createdAt(), current.updatedAt()), clock.instant());
        return get(userId, id);
    }

    public void saveDraft(long userId, long id, String draft) {
        get(userId, id);
        String value = draft == null ? null : draft.length() > 20_000 ? draft.substring(0, 20_000) : draft;
        mapper.updateDraft(userId, id, value);
    }

    public void select(long userId, long id, String type, long itemId, boolean selected) {
        get(userId, id);
        if (!SELECTION_TYPES.contains(type)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的选用类型");
        }
        if (selected) {
            mapper.addSelection(id, type, itemId, clock.instant());
        } else {
            mapper.removeSelection(id, type, itemId);
        }
    }

    public void delete(long userId, long id) {
        get(userId, id);
        mapper.delete(userId, id);
    }

    public void touch(long id) {
        mapper.touch(id, clock.instant());
    }

    private void validate(long userId, Setup setup) {
        if (setup.mode() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择创作模式");
        }
        if (setup.creatorId() != null) {
            creators.get(userId, setup.creatorId());
        }
        if (setup.referenceVideoId() != null) {
            references.get(userId, setup.referenceVideoId());
        }
        if (setup.replaceMode() != null && setup.replaceMode() != ReplaceMode.NONE && setup.mode() != Mode.REFERENCE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "人物／商品替换是参考视频复刻的子模式");
        }
    }

    private static String title(Setup setup) {
        String title = setup.title() == null || setup.title().isBlank()
                ? (setup.mode() == Mode.REFERENCE ? "参考视频复刻" : "同风格创作") : setup.title().trim();
        return title.length() > 100 ? title.substring(0, 100) : title;
    }
}
