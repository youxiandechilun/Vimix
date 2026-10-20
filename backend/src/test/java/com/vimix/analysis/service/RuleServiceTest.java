package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.RuleRow;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.service.CreatorService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 规则 Skill：工作台加载与导出使用同一份 SKILL.md；早期未加引号的版本按结构化规则重新生成。 */
class RuleServiceTest {

    private final AnalysisMapper mapper = mock(AnalysisMapper.class);
    private final CreatorService creators = mock(CreatorService.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final RuleService service = new RuleService(mapper, creators, json, Clock.systemUTC());
    private final CreatorRow creator = new CreatorRow(7, 1, "DOUYIN", "uid", "Ann: \"测\" #1", null, null, null, null,
            null, null, null, null, false, Instant.now());
    private final CreatorRuleBody body = new CreatorRuleBody("先抛问题", "钩子—展开—收尾", "近景为主", "{主题}", "样本 3 条",
            "无", "示例", "自检", "PRELIMINARY");

    private RuleVersionRow version(String markdown) {
        return new RuleVersionRow(5, 3, 2, "ADOPTED", json.writeValueAsString(body), markdown, 3, "AGENT", false,
                Instant.now());
    }

    @Test
    void generatedMarkdownQuotesDescriptionAndIsUsedAsIs() {
        String markdown = RuleService.skillMarkdown(creator, "默认系列", body, 3);
        assertTrue(markdown.contains("description: \"Ann: \\\"测\\\" #1「默认系列」系列的创作规则"));
        var skill = service.skill(1, version(markdown));
        assertEquals(markdown, skill.source());
        assertTrue(skill.name().startsWith("creator-7-"));
        verifyNoInteractions(creators);
    }

    @Test
    void legacyUnquotedMarkdownIsRegeneratedFromTheSameVersion() {
        when(mapper.rule(1, 3)).thenReturn(Optional.of(new RuleRow(3, 1, 7, "默认系列", 5L, Instant.now())));
        when(creators.get(1, 7)).thenReturn(creator);
        String legacy = "---\nname: creator-7-1\ndescription: Ann: 旧格式\nversion: 1.0.0\n---\n\n正文\n";
        var skill = service.skill(1, version(legacy));
        assertEquals(RuleService.skillMarkdown(creator, "默认系列", body, 3), skill.source());
    }

    @Test
    void oversizedSkillIsTruncatedWithinTheByteLimit() {
        CreatorRuleBody huge = new CreatorRuleBody("字".repeat(40_000), "结构", null, null, null, null, null, null, "STABLE");
        String markdown = RuleService.skillMarkdown(creator, "默认系列", huge, 1);
        var skill = service.skill(1, version(markdown));
        assertTrue(skill.source().getBytes(StandardCharsets.UTF_8).length <= RuleService.MAX_SKILL_BYTES);
        assertTrue(skill.source().endsWith("（规则内容过长，已截断）\n"));
    }
}
