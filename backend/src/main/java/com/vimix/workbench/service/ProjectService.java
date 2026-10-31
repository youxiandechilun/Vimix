package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 创作项目（工作台会话）：按博主组织；两种主模式＋复刻快捷子模式。选择、切换与草稿保存不分析、不生成、不扣积分，
 * 也不延长任何临时内容期限。右侧资料须明确选用才进入当前创作。
 */
@Service
public class ProjectService {

    public enum Mode { SAME_STYLE, REFERENCE }

    public enum ReplaceMode { NONE, PERSON, PRODUCT, BOTH }

    public enum Workspace { WORKBENCH, STUDIO }

    public static final Set<String> SELECTION_TYPES = Set.of("REFERENCE", "ANALYSIS", "RULE", "ASSET", "PROFILE");

    public record Setup(Long creatorId, Mode mode, ReplaceMode replaceMode, String title, Long referenceVideoId,
            Long ruleVersionId, Workspace workspace) {
        public Setup(Long creatorId, Mode mode, ReplaceMode replaceMode, String title, Long referenceVideoId,
                Long ruleVersionId) {
            this(creatorId, mode, replaceMode, title, referenceVideoId, ruleVersionId, null);
        }
    }

    private final ProjectMapper mapper;
    private final CreatorService creators;
    private final ReferenceService references;
    private final Clock clock;
    private final GenerationInputMapper generationInputs;

    public ProjectService(ProjectMapper mapper, CreatorService creators, ReferenceService references, Clock clock,
            GenerationInputMapper generationInputs) {
        this.mapper = mapper;
        this.creators = creators;
        this.references = references;
        this.clock = clock;
        this.generationInputs = generationInputs;
    }

    public List<ProjectRow> list(long userId) {
        return mapper.list(userId);
    }

    public List<ProjectRow> list(long userId, Workspace workspace) {
        return mapper.listScoped(userId, (workspace == null ? Workspace.WORKBENCH : workspace).name());
    }

    /** 项目管理独立分页，不受侧栏最近 200 个项目的限制。 */
    public PageResult<ProjectRow> manage(long userId, boolean archived, String keyword, int page, int pageSize) {
        int current = Math.max(1, page), size = PageResult.clampSize(pageSize);
        String search = keyword == null || keyword.isBlank() ? null : keyword.strip();
        long offset = (long) (current - 1) * size;
        return new PageResult<>(mapper.manage(userId, archived, search, size, offset),
                mapper.manageCount(userId, archived, search), current, size);
    }

    /** 只修改名称；不重建设置或触及项目选用关系。 */
    @Transactional
    public ProjectRow rename(long userId, long id, String title) {
        ProjectRow current = lock(userId, id);
        String value = title == null ? "" : title.strip();
        if (value.isEmpty() || value.length() > 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "项目名称需为 1–100 个字符");
        }
        if (value.equals(current.title())) return current;
        if (mapper.rename(userId, id, value, clock.instant()) != 1) throw BusinessException.notFound();
        return get(userId, id);
    }

    public ProjectRow get(long userId, long id) {
        return mapper.find(userId, id).orElseThrow(BusinessException::notFound);
    }

    public List<SelectionRow> selections(long userId, long id) {
        get(userId, id);
        return mapper.selections(id);
    }

    @Transactional
    public ProjectRow create(long userId, Setup setup) {
        validate(userId, setup);
        GeneratedId key = new GeneratedId();
        Instant now = clock.instant();
        mapper.insert(key, new ProjectRow(0, userId, setup.creatorId(), setup.mode().name(),
                (setup.replaceMode() == null ? ReplaceMode.NONE : setup.replaceMode()).name(), title(setup),
                "DRAFT", setup.referenceVideoId(), setup.ruleVersionId(), null, null, null, now, now,
                (setup.workspace() == null ? Workspace.WORKBENCH : setup.workspace()).name()), now);
        if (setup.referenceVideoId() != null) {
            mapper.addSelection(key.value(), "REFERENCE", setup.referenceVideoId(), now);
        }
        if (setup.ruleVersionId() != null) mapper.addSelection(key.value(), "RULE", setup.ruleVersionId(), now);
        return get(userId, key.value());
    }

    /** 切换模式／来源：不适用的来源由客户端提示重选，服务端只保存明确提交的设置。 */
    @Transactional
    public ProjectRow updateSetup(long userId, long id, Setup setup) {
        ProjectRow current = lock(userId, id);
        validate(userId, setup);
        mapper.updateSetup(new ProjectRow(id, userId, setup.creatorId(), setup.mode().name(),
                (setup.replaceMode() == null ? ReplaceMode.NONE : setup.replaceMode()).name(),
                setup.title() == null || setup.title().isBlank() ? current.title() : title(setup), current.status(),
                setup.referenceVideoId(), setup.ruleVersionId(), current.draftText(), current.textModelId(),
                current.reasoningEffort(), current.createdAt(), current.updatedAt(), current.workspace()), clock.instant());
        replacePrimaryReference(id, current.referenceVideoId(), setup.referenceVideoId(), clock.instant());
        replaceRuleSelection(id, setup.ruleVersionId(), clock.instant());
        return get(userId, id);
    }

    public void saveDraft(long userId, long id, String draft) {
        get(userId, id);
        String value = draft == null ? null : draft.length() > 20_000 ? draft.substring(0, 20_000) : draft;
        mapper.updateDraft(userId, id, value);
    }

    @Transactional
    public void select(long userId, long id, String type, long itemId, boolean selected) {
        ProjectRow current = lock(userId, id);
        if (!SELECTION_TYPES.contains(type)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的选用类型");
        }
        if ("RULE".equals(type)) {
            Long next = selected ? Long.valueOf(itemId) : remainingRule(current, itemId);
            if (selected) validateRule(userId, current.creatorId(), itemId);
            Instant now = clock.instant();
            replaceRuleSelection(id, next, now);
            mapper.updateRuleSelection(id, next, now);
        } else if (selected) {
            if ("ANALYSIS".equals(type)) validateAnalysis(userId, current.creatorId(), itemId);
            if ("PROFILE".equals(type)) mapper.profileSelectionTarget(userId, itemId).orElseThrow(BusinessException::notFound);
            mapper.addSelection(id, type, itemId, clock.instant());
        } else {
            mapper.removeSelection(id, type, itemId);
            if ("REFERENCE".equals(type) && Objects.equals(current.referenceVideoId(), itemId)) {
                mapper.updateReferenceSelection(id, null, clock.instant());
            }
        }
    }

    private ProjectRow lock(long userId, long id) {
        return mapper.lock(id).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
    }

    /** 旧客户端迟到的“取消 A”不能把刚选用的 B 清掉；同时修正早期两处存储不一致。 */
    private Long remainingRule(ProjectRow project, long removed) {
        if (Objects.equals(project.ruleVersionId(), removed)) return null;
        if (project.ruleVersionId() != null) return project.ruleVersionId();
        return mapper.selections(project.id()).stream().filter(s -> "RULE".equals(s.itemType()) && s.itemId() != removed)
                .map(SelectionRow::itemId).reduce((first, last) -> last).orElse(null);
    }

    private void replaceRuleSelection(long projectId, Long versionId, Instant now) {
        mapper.clearRuleSelections(projectId);
        if (versionId != null) mapper.addSelection(projectId, "RULE", versionId, now);
    }

    /** 更换主参考只替换原主参考那一项，保留用户额外加入的其他参考视频。 */
    private void replacePrimaryReference(long projectId, Long previous, Long next, Instant now) {
        if (previous != null && !Objects.equals(previous, next)) mapper.removeSelection(projectId, "REFERENCE", previous);
        if (next != null) mapper.addSelection(projectId, "REFERENCE", next, now);
    }

    @Transactional
    public void delete(long userId, long id) {
        lock(userId, id);
        if (mapper.hasUnfinishedWork(userId, id)) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "聊天中仍有进行中的任务，请等待任务结束后再删除");
        }
        preserveRecoveryInputs(userId, id);
        if (mapper.delete(userId, id) != 1) throw BusinessException.notFound();
    }

    /** 聊天删除不结束对账；旧任务在方案移除后仍能按原供应商任务查询。 */
    private void preserveRecoveryInputs(long userId, long projectId) {
        Instant now = clock.instant();
        for (var input : generationInputs.legacyRecoveryInputs(userId, projectId)) {
            if (input.modelId() == null || input.prompt() == null || input.durationMs() == null || input.shotNo() == null) {
                throw new BusinessException(ErrorCode.CONFLICT,
                        "待核实媒体任务的原始输入不完整，暂时无法删除聊天，请先在后台完成结果核实");
            }
            generationInputs.insert(new InputRow(input.stepId(), input.stage(), input.modelId(), input.prompt(),
                    input.durationMs(), input.shotNo(), null, null, null, "[]", now));
        }
    }

    public void touch(long id) {
        mapper.touch(id, clock.instant());
    }

    private void validate(long userId, Setup setup) {
        if (setup == null || setup.mode() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择创作模式");
        }
        if (setup.creatorId() != null) {
            creators.get(userId, setup.creatorId());
        }
        if (setup.referenceVideoId() != null) {
            references.get(userId, setup.referenceVideoId());
        }
        if (setup.ruleVersionId() != null) validateRule(userId, setup.creatorId(), setup.ruleVersionId());
        if (setup.replaceMode() != null && setup.replaceMode() != ReplaceMode.NONE && setup.mode() != Mode.REFERENCE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "人物／商品替换是参考视频复刻的子模式");
        }
    }

    private void validateRule(long userId, Long creatorId, long versionId) {
        var rule = mapper.ruleSelectionTarget(userId, versionId).orElseThrow(BusinessException::notFound);
        if (!Set.of("ADOPTED", "SUPERSEDED").contains(rule.status())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先采用规则，再加入当前创作");
        }
        if (creatorId != null && rule.creatorId() != null && !creatorId.equals(rule.creatorId())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择当前博主的创作规则");
        }
    }

    private void validateAnalysis(long userId, Long creatorId, long analysisId) {
        var analysis = mapper.analysisSelectionTarget(userId, analysisId).orElseThrow(BusinessException::notFound);
        if (creatorId != null && !Objects.equals(creatorId, analysis.creatorId())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择当前博主的视频文案");
        }
    }

    private static String title(Setup setup) {
        String title = setup.title() == null || setup.title().isBlank()
                ? (setup.mode() == Mode.REFERENCE ? "参考视频复刻" : "同风格创作") : setup.title().trim();
        return title.length() > 100 ? title.substring(0, 100) : title;
    }
}
