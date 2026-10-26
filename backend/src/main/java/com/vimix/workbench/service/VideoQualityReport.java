package com.vimix.workbench.service;

import java.util.List;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/** 内容判断与文件交付分开记录；缺项、解析失败和不可验证绝不默认为通过。 */
public record VideoQualityReport(String verdict,String summary,List<Check> checks) {
    public record Check(String name,String result,String detail) { }
    public static final Set<String> REQUIRED=Set.of("ACTION","CONTINUITY","IDENTITY","FRAMING","AUDIO","LIP_SYNC");
    public static VideoQualityReport uncertain(String message) {
        return new VideoQualityReport("NEEDS_REVIEW",message,List.of(new Check("EXECUTION","UNCERTAIN",message)));
    }
    static VideoQualityReport parse(String text,JsonMapper json) {
        try {
            String value=text==null ? "" : text.strip().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
            if (value.length()>16000) return uncertain("验收结果过长，未确认内容是否合格");
            var report=json.readValue(value,VideoQualityReport.class);
            if (report.checks()==null || report.checks().size()!=REQUIRED.size() || report.summary()==null || report.summary().isBlank()
                    || report.summary().length()>1000 || !Set.of("PASS","REWORK","NEEDS_REVIEW").contains(report.verdict())
                    || !report.checks().stream().map(Check::name).collect(java.util.stream.Collectors.toSet()).equals(REQUIRED)
                    || report.checks().stream().anyMatch(c->!Set.of("PASS","FAIL","UNCERTAIN","NOT_REQUIRED").contains(c.result())
                        || c.detail()==null || c.detail().length()>1200)) return uncertain("验收结果缺少有效检查项，不能认定内容通过");
            String verdict=report.checks().stream().anyMatch(c->"FAIL".equals(c.result())) ? "REWORK"
                    : report.checks().stream().anyMatch(c->"UNCERTAIN".equals(c.result())) ? "NEEDS_REVIEW" : report.verdict();
            return new VideoQualityReport(verdict,report.summary(),List.copyOf(report.checks()));
        } catch (RuntimeException invalid) { return uncertain("内容验收没有返回有效结构，结果保留待检查"); }
    }
}
