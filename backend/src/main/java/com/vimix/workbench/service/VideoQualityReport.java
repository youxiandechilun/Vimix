package com.vimix.workbench.service;

import java.util.List;
import java.util.Set;
import java.util.ArrayList;
import java.util.ArrayDeque;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 内容判断与文件交付分开记录；缺项、解析失败和不可验证绝不默认为通过。 */
public record VideoQualityReport(String verdict,String summary,List<Check> checks) {
    public record Check(String name,String result,String detail) { }
    public static final Set<String> REQUIRED=Set.of("ACTION","CONTINUITY","IDENTITY","FRAMING","AUDIO","LIP_SYNC");
    private static final JsonMapper STRICT_JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> FIELDS=Set.of("verdict","summary","checks"),CHECK_FIELDS=Set.of("name","result","detail");
    public static VideoQualityReport uncertain(String message) {
        return new VideoQualityReport("NEEDS_REVIEW",message,List.of(new Check("EXECUTION","UNCERTAIN",message)));
    }
    static VideoQualityReport parse(String text,JsonMapper json) {
        try {
            String value=text==null ? "" : text.strip();
            if (value.length()>16000) return uncertain("验收结果过长，未确认内容是否合格");
            String object=uniqueObject(value);if(object==null)return uncertain("内容验收没有返回有效结构，结果保留待检查");
            var node=STRICT_JSON.readTree(object);
            if(!node.isObject()||!fields(node).equals(FIELDS)||!node.path("verdict").isString()||!node.path("summary").isString()||!node.path("checks").isArray())
                return uncertain("验收结果缺少有效检查项，不能认定内容通过");
            var checks=new ArrayList<Check>();for(var item:node.path("checks")){
                if(!item.isObject()||!fields(item).equals(CHECK_FIELDS)||!item.path("name").isString()||!item.path("result").isString()||!item.path("detail").isString())
                    return uncertain("验收结果缺少有效检查项，不能认定内容通过");
                checks.add(new Check(item.path("name").asString(),item.path("result").asString(),item.path("detail").asString()));
            }
            var report=new VideoQualityReport(node.path("verdict").asString(),node.path("summary").asString(),checks);
            if (report.checks()==null || report.checks().size()!=REQUIRED.size() || report.summary()==null || report.summary().isBlank()
                    || report.summary().length()>1000 || !Set.of("PASS","REWORK","NEEDS_REVIEW").contains(report.verdict())
                    || !report.checks().stream().map(Check::name).collect(java.util.stream.Collectors.toSet()).equals(REQUIRED)
                    || report.checks().stream().anyMatch(c->!Set.of("PASS","FAIL","UNCERTAIN","NOT_REQUIRED").contains(c.result())
                        || c.detail()==null || c.detail().length()>1200)) return uncertain("验收结果缺少有效检查项，不能认定内容通过");
            String verdict="REWORK".equals(report.verdict())||report.checks().stream().anyMatch(c->"FAIL".equals(c.result())) ? "REWORK"
                    : "NEEDS_REVIEW".equals(report.verdict())||report.checks().stream().anyMatch(c->"UNCERTAIN".equals(c.result())) ? "NEEDS_REVIEW" : report.verdict();
            return new VideoQualityReport(verdict,report.summary(),List.copyOf(report.checks()));
        } catch (RuntimeException invalid) { return uncertain("内容验收没有返回有效结构，结果保留待检查"); }
    }
    private static Set<String> fields(tools.jackson.databind.JsonNode node){var names=new java.util.HashSet<String>();node.propertyNames().forEach(names::add);return names;}
    /** Public progress text may surround one report; never choose between multiple or incomplete JSON values. */
    private static String uniqueObject(String text){
        int start=-1,end=-1;boolean quoted=false,escaped=false;var stack=new ArrayDeque<Character>();
        for(int i=0;i<text.length();i++){char c=text.charAt(i);
            if(start<0){if(c=='{'||c=='['){start=i;stack.push(c);}else if(c=='}'||c==']')return null;continue;}
            if(end>=0){if(c=='{'||c=='['||c=='}'||c==']')return null;continue;}
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;continue;}
            if(c=='"'){quoted=true;continue;}
            if(c=='{'||c=='[')stack.push(c);
            else if(c=='}'||c==']'){if(stack.isEmpty()||stack.pop()!=(c=='}'?'{':'['))return null;if(stack.isEmpty())end=i;}
        }
        return start>=0&&end>=start&&stack.isEmpty()&&!quoted&&text.charAt(start)=='{'?text.substring(start,end+1):null;
    }
}
