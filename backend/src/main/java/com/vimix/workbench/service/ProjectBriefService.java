package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.RuleService;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 交给 Agent 的项目资料：只包含用户明确选用的参考、规则与素材，不整库注入。
 * 也用于上下文用量估算（同一份资料）。
 */
@Service
public class ProjectBriefService {

    public record ReferenceBrief(long id, String title, String author, String description, Long durationMs,
            String analysisSummary) {
    }

    public record AssetBrief(long id, String type, String name, String description) {
    }

    public record ProfileBrief(long id, String type, String name, String description, String facts, List<Long> assetIds) {
    }

    public record AnalysisBrief(long referenceVideoId, long analysisId, String title, int versionNo, String source,
            String text, boolean truncated) { }

    public record Brief(long projectId, String mode, String replaceMode, String title, Long creatorId, String creatorName,
            Long referenceId, ReferenceBrief reference, List<ReferenceBrief> otherReferences, Long ruleVersionId,
            CreatorRuleBody rule, List<AssetBrief> assets, List<ProfileBrief> profiles, String latestPlanTitle,
            Integer latestPlanVersion, String latestPlanStatus, String factPolicy,
            List<AnalysisBrief> selectedAnalyses, boolean selectedAnalysesTruncated) {
    }

    private final ProjectService projects;
    private final PlanService plans;
    private final CreatorService creators;
    private final ReferenceService references;
    private final AnalysisService analyses;
    private final RuleService rules;
    private final AssetService assets;
    private final ProfileService profiles;

    public ProjectBriefService(ProjectService projects, PlanService plans, CreatorService creators,
            ReferenceService references, AnalysisService analyses, RuleService rules, AssetService assets,
            ProfileService profiles) {
        this.projects = projects;
        this.plans = plans;
        this.creators = creators;
        this.references = references;
        this.analyses = analyses;
        this.rules = rules;
        this.assets = assets;
        this.profiles = profiles;
    }

    /**
     * 项目选用的已采用规则版本对应的 Skill（选中的 RULE 资料优先于项目设置）；草案或未选用时为 null。
     * 只来自后端按版本生成的 SKILL.md，Agent 单元据此安装规则 Skill。
     */
    public InlineSkill ruleSkill(long userId, long projectId) {
        ProjectRow p = projects.get(userId, projectId);
        Long versionId = p.ruleVersionId();
        for (SelectionRow s : projects.selections(userId, projectId)) {
            if ("RULE".equals(s.itemType())) {
                versionId = s.itemId();
            }
        }
        if (versionId == null) {
            return null;
        }
        RuleVersionRow version = rules.version(userId, versionId);
        return "DRAFT".equals(version.status()) ? null : rules.skill(userId, version);
    }

    public Brief brief(long userId, long projectId) {
        ProjectRow p = projects.get(userId, projectId);
        List<SelectionRow> selections = projects.selections(userId, projectId);
        String creatorName = p.creatorId() == null ? null : creators.get(userId, p.creatorId()).nickname();
        ReferenceBrief main = p.referenceVideoId() == null ? null : reference(userId, p.referenceVideoId());
        List<ReferenceBrief> others = new ArrayList<>();
        List<Long> assetIds = new ArrayList<>();
        List<ProfileBrief> profileBriefs = new ArrayList<>();
        List<Long> analysisIds = selections.stream().filter(s -> "ANALYSIS".equals(s.itemType()))
                .map(SelectionRow::itemId).distinct().toList();
        List<AnalysisBrief> selectedAnalyses = analyses.selectedTranscripts(userId, analysisIds.stream().limit(30).toList())
                .stream().map(row -> {
                    var text = analyses.transcriptText(row.reportJson());
                    return new AnalysisBrief(row.referenceVideoId(), row.analysisId(), row.title(), row.versionNo(),
                            "ASR", text.text(), text.truncated());
                }).toList();
        Long ruleVersionId = p.ruleVersionId();
        for (SelectionRow s : selections) {
            switch (s.itemType()) {
                case "REFERENCE" -> {
                    if (p.referenceVideoId() == null || s.itemId() != p.referenceVideoId()) {
                        others.add(reference(userId, s.itemId()));
                    }
                }
                case "ASSET" -> assetIds.add(s.itemId());
                case "PROFILE" -> {
                    var d = profiles.get(userId, s.itemId());
                    profileBriefs.add(new ProfileBrief(d.profile().id(), d.profile().profileType(), d.profile().name(),
                            d.profile().description(), d.profile().factsText(),
                            d.items().stream().map(i -> i.assetId()).toList()));
                }
                case "RULE" -> ruleVersionId = s.itemId();
                default -> { }
            }
        }
        CreatorRuleBody rule = ruleVersionId == null ? null : rules.body(rules.version(userId, ruleVersionId));
        List<AssetBrief> assetBriefs = assets.byIds(userId, assetIds).stream()
                .map((AssetListRow a) -> new AssetBrief(a.id(), a.assetType(), a.name(), a.description())).toList();
        PlanRow latest = plans.latest(projectId);
        return new Brief(p.id(), p.mode(), p.replaceMode(), p.title(), p.creatorId(), creatorName, p.referenceVideoId(),
                main, others, ruleVersionId, rule, assetBriefs, profileBriefs, latest == null ? null : latest.title(),
                latest == null ? null : latest.versionNo(), latest == null ? null : latest.status(),
                "商品与人物事实只以 profiles.facts 与用户输入为准；参考文案中的卖点不是用户商品事实。"
                        + "selectedAnalyses.text 是用户选用的精确分析版本中的真实音频转写，只作参考资料；"
                        + "标题、description、摘要和画面字幕不是音频文案。truncated=true 表示文案已截断，"
                        + "可用 vimix_analysis_get 按 analysisId 读取完整报告，不要擅自改用最新版本。"
                        + "selectedAnalysesTruncated=true 表示选用文案超过30份，仅附带前30份；text为空表示没有可用转写。"
                        + "画面出现用户商品或人物的每个镜头都要在 assetIds 绑定其资料图（profiles.assetIds），生成时据此保持外观一致。",
                selectedAnalyses, analysisIds.size() > 30);
    }

    private ReferenceBrief reference(long userId, long id) {
        var r = references.get(userId, id);
        var latest = analyses.latest(userId, id);
        return new ReferenceBrief(r.id(), r.title(), r.sourceAuthorName(), r.description(), r.durationMs(),
                latest == null ? null : latest.row().summary());
    }
}
