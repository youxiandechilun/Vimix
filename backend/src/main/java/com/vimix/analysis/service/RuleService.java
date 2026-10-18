package com.vimix.analysis.service;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.RuleRow;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.service.CreatorService;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 博主／系列创作规则：结构化规则与对应 SKILL.md 同一版本保存；Agent 产出为草案，用户采用后才供创作引用。
 * 规则更新创建新版本，已提交项目引用的版本不变。
 */
@Service
public class RuleService {

    public record RuleView(RuleRow rule, RuleVersionRow current, List<RuleVersionRow> versions) {
    }

    private final AnalysisMapper mapper;
    private final CreatorService creators;
    private final JsonMapper json;
    private final Clock clock;

    public RuleService(AnalysisMapper mapper, CreatorService creators, JsonMapper json, Clock clock) {
        this.mapper = mapper;
        this.creators = creators;
        this.json = json;
        this.clock = clock;
    }

    public List<RuleView> byCreator(long userId, long creatorId) {
        creators.get(userId, creatorId);
        return mapper.rules(userId, creatorId).stream().map(this::view).toList();
    }

    public List<RuleView> all(long userId) {
        return mapper.allRules(userId).stream().map(this::view).toList();
    }

    public RuleView get(long userId, long ruleId) {
        return view(mapper.rule(userId, ruleId).orElseThrow(BusinessException::notFound));
    }

    public RuleVersionRow version(long userId, long versionId) {
        RuleVersionRow version = mapper.ruleVersion(versionId).orElseThrow(BusinessException::notFound);
        mapper.rule(userId, version.ruleId()).orElseThrow(BusinessException::notFound);
        return version;
    }

    public CreatorRuleBody body(RuleVersionRow version) {
        return json.readValue(version.bodyJson(), CreatorRuleBody.class);
    }

    public List<Long> samples(long versionId) {
        return mapper.samples(versionId);
    }

    /** author: AGENT（草案）/ USER（手动编辑后的新版本，直接采用）。 */
    @Transactional
    public RuleVersionRow saveVersion(long userId, long creatorId, String seriesName, CreatorRuleBody body,
            List<Long> analysisIds, String author, boolean isDev) {
        CreatorRow creator = creators.get(userId, creatorId);
        String series = seriesName == null || seriesName.isBlank() ? "默认系列" : seriesName.trim();
        if (series.length() > 64 || body == null || body.strategy() == null || body.structure() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "规则需包含系列、策略与表达结构");
        }
        mapper.insertRule(userId, creatorId, series, clock.instant());
        RuleRow rule = mapper.ruleBySeries(creatorId, series).orElseThrow();
        int samples = analysisIds == null ? 0 : (int) analysisIds.stream().distinct().count();
        String status = "USER".equals(author) ? "ADOPTED" : "DRAFT";
        GeneratedId key = new GeneratedId();
        mapper.insertRuleVersion(key, new RuleVersionRow(0, rule.id(), mapper.maxRuleVersion(rule.id()) + 1, status,
                json.writeValueAsString(body), skillMarkdown(creator, series, body, samples), samples, author, isDev, null),
                clock.instant());
        if (analysisIds != null) {
            for (Long id : analysisIds.stream().distinct().toList()) {
                mapper.insertSample(key.value(), id);
            }
        }
        if ("ADOPTED".equals(status)) {
            mapper.supersedeAdopted(rule.id(), key.value());
            mapper.setCurrentVersion(rule.id(), key.value());
        }
        return mapper.ruleVersion(key.value()).orElseThrow();
    }

    @Transactional
    public RuleVersionRow adopt(long userId, long versionId) {
        RuleVersionRow version = version(userId, versionId);
        mapper.adopt(versionId);
        mapper.supersedeAdopted(version.ruleId(), versionId);
        mapper.setCurrentVersion(version.ruleId(), versionId);
        return mapper.ruleVersion(versionId).orElseThrow();
    }

    private RuleView view(RuleRow rule) {
        List<RuleVersionRow> versions = mapper.ruleVersions(rule.id());
        RuleVersionRow current = rule.currentVersionId() == null ? null
                : versions.stream().filter(v -> v.id() == rule.currentVersionId()).findFirst().orElse(null);
        return new RuleView(rule, current, versions);
    }

    /** 生成当前用户可由 SDK SkillManager 加载的博主风格 Skill 文本：只含规则、变量、示例与边界。 */
    static String skillMarkdown(CreatorRow creator, String series, CreatorRuleBody b, int samples) {
        String name = ("creator-" + creator.id() + "-" + Math.abs(series.hashCode())).toLowerCase();
        return "---\nname: " + name + "\ndescription: " + creator.nickname() + "「" + series
                + "」系列的创作规则（样本 " + samples + " 条，" + ("STABLE".equals(b.confidence()) ? "稳定" : "初步")
                + "），用于同风格创作；不包含参考商品事实。\nversion: 1.0.0\n---\n\n"
                + "## 创作策略\n" + nz(b.strategy()) + "\n\n## 表达结构\n" + nz(b.structure()) + "\n\n## 视听方法\n"
                + nz(b.audiovisual()) + "\n\n## 模板变量\n" + nz(b.variables()) + "\n\n## 证据与反例\n" + nz(b.evidence())
                + "\n" + nz(b.counterExamples()) + "\n\n## 使用示例\n" + nz(b.examples()) + "\n\n## 自检\n" + nz(b.checklist()) + "\n";
    }

    private static String nz(String value) {
        return value == null || value.isBlank() ? "（未提供）" : value;
    }
}
