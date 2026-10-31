package com.vimix.analysis.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.RuleRow;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.service.CreatorService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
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

    /** 规则 Skill 的 SKILL.md 上限（UTF-8 字节）；宿主同样校验，超出部分截断。 */
    public static final int MAX_SKILL_BYTES = 48 * 1024;
    private static final Pattern SKILL_NAME = Pattern.compile("\\A---\\r?\\nname: ((?:creator|reference)-[a-z0-9-]{3,56})\\r?\\ndescription: \"");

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

    public List<RuleView> byReference(long userId, long videoId) {
        mapper.ruleReferenceSource(userId, videoId).orElseThrow(BusinessException::notFound);
        return mapper.referenceRules(userId, videoId).stream().map(this::view).toList();
    }

    public RuleView get(long userId, long ruleId) {
        return view(mapper.rule(userId, ruleId).orElseThrow(BusinessException::notFound));
    }

    /** 名称属于规则本身；重命名保留所有版本快照及工作台已经引用的版本 ID。 */
    @Transactional
    public RuleView rename(long userId, long ruleId, String name) {
        String normalized = name == null ? "" : name.strip();
        if (normalized.isBlank() || normalized.length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "规则名称需为 1—64 个字符");
        }
        RuleRow rule = mapper.ruleForUpdate(userId, ruleId).orElseThrow(BusinessException::notFound);
        if (rule.seriesName().equals(normalized)) {
            return view(rule);
        }
        var duplicate = rule.creatorId() == null
                ? mapper.referenceRuleByName(userId, rule.referenceVideoId(), normalized)
                : mapper.ruleBySeries(rule.creatorId(), normalized);
        if (duplicate.filter(other -> other.id() != ruleId).isPresent()) {
            throw duplicateName(rule.creatorId() == null);
        }
        try {
            if (mapper.renameRule(userId, ruleId, normalized) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        } catch (DuplicateKeyException ex) {
            throw duplicateName(rule.creatorId() == null);
        }
        return get(userId, ruleId);
    }

    private static BusinessException duplicateName(boolean reference) {
        return new BusinessException(ErrorCode.CONFLICT, reference ? "该参考视频下已有同名规则，请使用其他名称"
                : "该博主下已有同名规则，请使用其他名称");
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
        RuleRow rule = mapper.ruleBySeriesForUpdate(userId, creatorId, series).orElseThrow(BusinessException::notFound);
        return persistVersion(creator, rule, body, analysisIds, author, isDev);
    }

    /** 单视频规则具有独立来源，不创建博主，也不改变视频归属。 */
    @Transactional
    public RuleVersionRow saveReferenceVersion(long userId, long videoId, String seriesName, CreatorRuleBody body,
            List<Long> analysisIds, String author, boolean isDev) {
        mapper.ruleReferenceSource(userId, videoId).orElseThrow(BusinessException::notFound);
        String series = seriesName == null || seriesName.isBlank() ? "单视频创作规则" : seriesName.trim();
        if (series.length() > 64 || body == null || body.strategy() == null || body.structure() == null
                || analysisIds == null || analysisIds.size() != 1 || analysisIds.getFirst() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单视频规则需包含策略、表达结构与该视频的一份分析报告");
        }
        mapper.insertReferenceRule(userId, videoId, series, clock.instant());
        RuleRow rule = mapper.referenceRuleForUpdate(userId, videoId, series).orElseThrow(BusinessException::notFound);
        return persistVersion(null, rule, body, analysisIds, author, isDev);
    }

    /** 手动编辑已有规则按 ID 定位，与重命名在同一规则行上串行执行。 */
    @Transactional
    public RuleVersionRow saveVersionForRule(long userId, long ruleId, CreatorRuleBody body, List<Long> analysisIds) {
        RuleRow rule = mapper.ruleForUpdate(userId, ruleId).orElseThrow(BusinessException::notFound);
        if (body == null || body.strategy() == null || body.structure() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "规则需包含策略与表达结构");
        }
        return persistVersion(rule.creatorId() == null ? null : creators.get(userId, rule.creatorId()),
                rule, body, analysisIds, "USER", false);
    }

    private RuleVersionRow persistVersion(CreatorRow creator, RuleRow rule, CreatorRuleBody body,
            List<Long> analysisIds, String author, boolean isDev) {
        if (analysisIds != null) {
            for (Long id : analysisIds.stream().distinct().toList()) {
                boolean available = id != null && (rule.creatorId() == null
                        ? mapper.availableReferenceRuleSample(rule.userId(), rule.referenceVideoId(), rule.id(), id, "AGENT".equals(author))
                        : mapper.availableRuleSample(rule.userId(), rule.creatorId(), rule.id(), id, "AGENT".equals(author)));
                if (!available) {
                    throw new BusinessException(ErrorCode.NOT_FOUND, "所选分析报告已删除或不可用，请重新选择样本");
                }
            }
        }
        int samples = analysisIds == null ? 0 : (int) analysisIds.stream().distinct().count();
        if (rule.referenceVideoId() != null) {
            samples = samples == 0 ? 0 : 1;
            body = new CreatorRuleBody(body.strategy(), body.structure(), body.audiovisual(), body.variables(),
                    body.evidence(), body.counterExamples(), body.examples(), body.checklist(), "PRELIMINARY");
        }
        String status = "USER".equals(author) ? "ADOPTED" : "DRAFT";
        Integer latestVersion = mapper.latestRuleVersionForUpdate(rule.id());
        int nextVersion = latestVersion == null ? 1 : latestVersion + 1;
        GeneratedId key = new GeneratedId();
        mapper.insertRuleVersion(key, new RuleVersionRow(0, rule.id(), nextVersion, status,
                json.writeValueAsString(body), markdownForRule(rule, creator, body, samples), samples, author, isDev, null),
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
        // 与正文保存保持父规则→版本的取锁顺序，避免反向等待。
        mapper.ruleForUpdate(userId, version.ruleId()).orElseThrow(BusinessException::notFound);
        mapper.adopt(versionId);
        mapper.supersedeAdopted(version.ruleId(), versionId);
        mapper.setCurrentVersion(version.ruleId(), versionId);
        return mapper.ruleVersion(versionId).orElseThrow();
    }

    /**
     * 版本对应的规则 Skill：优先使用保存时生成的 SKILL.md；早期版本描述未加引号（博主昵称可能破坏 YAML），
     * 按同一版本的结构化规则重新生成。工作台加载与“查看／导出”使用同一份文本。
     */
    public InlineSkill skill(long userId, RuleVersionRow version) {
        String source = version.skillMarkdown();
        Matcher m = source == null ? null : SKILL_NAME.matcher(source);
        if (m == null || !m.find()) {
            RuleRow rule = mapper.rule(userId, version.ruleId()).orElseThrow(BusinessException::notFound);
            source = markdownForRule(rule, rule.creatorId() == null ? null : creators.get(userId, rule.creatorId()),
                    body(version), version.sampleCount());
            m = SKILL_NAME.matcher(source);
            m.find();
        }
        return new InlineSkill(m.group(1), capBytes(source));
    }

    private static String capBytes(String source) {
        if (source.getBytes(StandardCharsets.UTF_8).length <= MAX_SKILL_BYTES) {
            return source;
        }
        String note = "\n\n（规则内容过长，已截断）\n";
        int budget = MAX_SKILL_BYTES - note.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < source.length(); ) {
            int cp = source.codePointAt(i);
            int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (used + len > budget) {
                break;
            }
            out.appendCodePoint(cp);
            used += len;
            i += Character.charCount(cp);
        }
        return out + note;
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
        String description = creator.nickname() + "「" + series + "」系列的创作规则（样本 " + samples + " 条，"
                + ("STABLE".equals(b.confidence()) ? "稳定" : "初步") + "），用于同风格创作；不包含参考商品事实。";
        return skillMarkdown(name, description, b);
    }

    private String markdownForRule(RuleRow rule, CreatorRow creator, CreatorRuleBody body, int samples) {
        if (creator != null) return skillMarkdown(creator, rule.seriesName(), body, samples);
        var source = mapper.ruleReferenceSource(rule.userId(), rule.referenceVideoId()).orElseThrow(BusinessException::notFound);
        return skillMarkdown("reference-" + source.id() + "-" + Math.abs(rule.seriesName().hashCode()),
                "参考视频「" + source.title() + "」的「" + rule.seriesName() + "」创作规则（单视频样本，初步），用于创作参考；不包含参考商品事实。", body);
    }

    private static String skillMarkdown(String name, String description, CreatorRuleBody b) {
        return "---\nname: " + name + "\ndescription: " + yamlQuote(description) + "\nversion: 1.0.0\n---\n\n"
                + "## 创作策略\n" + nz(b.strategy()) + "\n\n## 表达结构\n" + nz(b.structure()) + "\n\n## 视听方法\n"
                + nz(b.audiovisual()) + "\n\n## 模板变量\n" + nz(b.variables()) + "\n\n## 证据与反例\n" + nz(b.evidence())
                + "\n" + nz(b.counterExamples()) + "\n\n## 使用示例\n" + nz(b.examples()) + "\n\n## 自检\n" + nz(b.checklist()) + "\n";
    }

    /** YAML 双引号字符串：转义反斜杠、引号与控制字符，昵称中的冒号、井号等不再破坏 frontmatter。 */
    static String yamlQuote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                default -> out.append(c < 0x20 || c == 0x7f ? ' ' : c);
            }
        }
        return out.append('"').toString();
    }

    private static String nz(String value) {
        return value == null || value.isBlank() ? "（未提供）" : value;
    }
}
