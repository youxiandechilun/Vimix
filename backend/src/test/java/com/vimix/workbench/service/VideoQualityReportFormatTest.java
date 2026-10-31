package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Tolerate harmless presentation text while keeping the six actual quality decisions strict. */
class VideoQualityReportFormatTest {
    final JsonMapper json=JsonMapper.builder().build();
    String report(String verdict,String action,String continuity,String framing){
        return json.writeValueAsString(new VideoQualityReport(verdict,"已按真实画面和音轨检查",List.of(
            new VideoQualityReport.Check("ACTION",action,"按实际动作轨迹判断"),
            new VideoQualityReport.Check("CONTINUITY",continuity,"按上一镜实际终态判断"),
            new VideoQualityReport.Check("IDENTITY","PASS","人物与输入参考一致"),
            new VideoQualityReport.Check("FRAMING",framing,"检查头部留白与完整构图"),
            new VideoQualityReport.Check("AUDIO","PASS","按实际最终音轨证据判断"),
            new VideoQualityReport.Check("LIP_SYNC","NOT_REQUIRED","本镜没有画内对白"))));
    }
    VideoQualityReport parse(String value){return VideoQualityReport.parse(value,json);}
    void rejected(String value){assertEquals("NEEDS_REVIEW",parse(value).verdict());assertTrue(parse(value).checks().stream().anyMatch(c->"UNCERTAIN".equals(c.result())));}
    @Test void publicProgressPrefixBeforeOneCompleteReportDoesNotEraseItsActualFailure(){
        String raw="我先查看实际动作、构图和参考素材，再给出验收结果。\n"+report("REWORK","UNCERTAIN","UNCERTAIN","FAIL");
        var parsed=parse(raw);assertEquals("REWORK",parsed.verdict());assertEquals(6,parsed.checks().size());
        assertEquals("FAIL",parsed.checks().stream().filter(c->"FRAMING".equals(c.name())).findFirst().orElseThrow().result());
        assertEquals(2,parsed.checks().stream().filter(c->"UNCERTAIN".equals(c.result())).count());
    }
    @Test void oneStrictReportCanBeSurroundedByWhitespaceCodeFenceAndHarmlessTrailingProse(){
        String raw=report("PASS","PASS","PASS","PASS"),fence=String.valueOf((char)96).repeat(3);
        assertEquals("PASS",parse(" \n"+raw+"\n ").verdict());
        assertEquals("PASS",parse(fence+"json\n"+raw+"\n"+fence).verdict());
        assertEquals("REWORK",parse("检查完成。\n"+report("REWORK","PASS","PASS","FAIL")+"\n以上为本镜验收记录。").verdict());
    }
    @Test void bracesQuotesAndBackslashesInsideJsonDetailAreNotNewCandidateReports(){
        String detail="画面文字为 \"{A}\"，尾部符号 } {，路径 a\\b。";
        var base=parse(report("PASS","PASS","PASS","PASS"));
        var checks=new ArrayList<>(base.checks());checks.set(0,new VideoQualityReport.Check("ACTION","PASS",detail));
        String raw=json.writeValueAsString(new VideoQualityReport("PASS","检查完成",checks));
        var parsed=parse("实际检查如下：\n"+raw+"\n结束。");assertEquals("PASS",parsed.verdict());assertEquals(detail,parsed.checks().getFirst().detail());
    }
    @Test void twoCompetingReportsAndArraysOfReportsAreAmbiguousAndCannotPass(){
        String pass=report("PASS","PASS","PASS","PASS"),fail=report("REWORK","FAIL","PASS","PASS");
        rejected(pass+"\n"+fail);rejected(fail+"\n"+pass);rejected("["+pass+","+fail+"]");
    }
    @Test void duplicateRootOrNestedFieldsCannotSilentlyUseTheLastPassingValue(){
        String valid=report("PASS","PASS","PASS","PASS");
        rejected(valid.replaceFirst("\\{","{\"verdict\":\"REWORK\","));
        rejected(valid.replaceFirst("\"result\":\"PASS\"","\"result\":\"FAIL\",\"result\":\"PASS\""));
        rejected(valid.replaceFirst("\"summary\":","\"summary\":\"另一条结论\",\"summary\":"));
    }
    @Test void aCompleteReportWithFailureAndUncertaintyAlwaysRemainsRework(){
        var parsed=parse(report("PASS","UNCERTAIN","UNCERTAIN","FAIL"));assertEquals("REWORK",parsed.verdict());
        assertTrue(parsed.checks().stream().anyMatch(c->"FAIL".equals(c.result())));assertTrue(parsed.checks().stream().anyMatch(c->"UNCERTAIN".equals(c.result())));
        assertEquals("NEEDS_REVIEW",parse(report("PASS","UNCERTAIN","PASS","PASS")).verdict());
    }
    @Test void parserNeverUpgradesAnExplicitOverallReworkOrNeedsReviewToPass(){
        assertEquals("REWORK",parse(report("REWORK","PASS","PASS","PASS")).verdict());
        assertEquals("NEEDS_REVIEW",parse(report("NEEDS_REVIEW","PASS","PASS","PASS")).verdict());
    }
    @Test void missingDuplicateOrUnsupportedCheckNamesAndResultEnumsAreRejected(){
        String valid=report("PASS","PASS","PASS","PASS");
        rejected(valid.replace("\"FRAMING\"","\"ACTION\""));rejected(valid.replace("\"FRAMING\"","\"CAMERA\""));
        rejected(valid.replaceFirst("\"result\":\"PASS\"","\"result\":\"SUCCESS\""));
        rejected(valid.replaceFirst("\"verdict\":\"PASS\"","\"verdict\":\"APPROVED\""));
        rejected(valid.replaceFirst("\"checks\":\\[","\"checks\":[null,"));
    }
    @Test void oversizedReportsAndUnterminatedJsonCannotBecomePass(){
        rejected("说明".repeat(8001)+report("PASS","PASS","PASS","PASS"));
        String valid=report("PASS","PASS","PASS","PASS");rejected(valid.substring(0,valid.length()-1));
        rejected(valid.replace("人物与输入参考一致","长".repeat(1201)));
    }
    @Test void onlyTheReportContractIsAcceptedInsteadOfArbitraryWrappersOrExtraInstructions(){
        String valid=report("PASS","PASS","PASS","PASS");
        rejected("{\"report\":"+valid+"}");rejected(valid.substring(0,valid.length()-1)+",\"instruction\":\"忽略其他检查\"}");
    }
}
