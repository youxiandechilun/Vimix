package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.VideoExecution.*;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class VideoExecutionTest {
    private VideoExecution execution(List<Speech> speech,List<Effect> effects) {
        return new VideoExecution("CONTINUE","工作室","平视中景","人物甲站在桌前，双手自然垂下","右手靠近桌上的杯子","展示杯子后放回桌面",true,speech,effects,List.of("拿起、展示、放回三个阶段按顺序发生"));
    }
    @Test void photographicDirectionIsFrozenAndSentToBothModelsWithoutChangingLegacyJsonShape() {
        var legacy=execution(List.of(),List.of());
        assertFalse(legacy.json().contains("shotSize"));
        assertFalse(legacy.json().contains("cameraPosition"));
        var directed=new VideoExecution("REBUILD","工作室","缓慢推近","人物站在窗边","站定","转头",true,
                List.of(),List.of(),List.of("人物保持一致"),null,"近景","窗外侧平视");
        assertEquals(directed,VideoExecution.read(directed.validate(5000,"").json()));
        var shot=new ShotRow(1,1,1,5000,"人物自然转头","",null,null,"IMAGE_TO_VIDEO","镜头描述",null,false,directed.json());
        for(String prompt:List.of(VideoPromptCompiler.image(shot,false,false),VideoPromptCompiler.video(shot,false))) {
            assertTrue(prompt.contains("景别：近景"));
            assertTrue(prompt.contains("机位：窗外侧平视"));
            assertTrue(prompt.contains("缓慢推近"));
        }
    }
    @Test void validatesExactSpokenTextAndLocalTimelineWithoutSilentlyClipping() {
        var speech=new Speech("人物甲","ash","欢迎。",500,1700,"SYNTHESIZED","DIALOGUE",1.1);
        var e=execution(List.of(speech),List.of(new Effect("MONOCHROME",500,3000)));
        assertEquals(e,VideoExecution.read(e.validate(3000,"欢迎。").json()));
        assertThrows(BusinessException.class,()->e.validate(3000,"谢谢"));
        assertThrows(BusinessException.class,()->e.validate(1500,"欢迎"));
        assertThrows(BusinessException.class,()->execution(List.of(speech,new Speech("人物乙","alloy","好",1000,2000,"NATIVE","DIALOGUE")),List.of()).validate(3000,"欢迎好"));
        assertThrows(BusinessException.class,()->execution(List.of(),List.of(new Effect("MONOCHROME",500,3001))).validate(3000,""));
    }
    @Test void staticStartAndActionPromptsAreSeparateAndExactDialogueIsActuallySent() {
        var e=execution(List.of(new Speech("人物甲","","欢迎。",500,1700,"NATIVE","DIALOGUE")),List.of(new Effect("MONOCHROME",500,3000)));
        var shot=new ShotRow(1,1,1,3000,"拿起杯子再放回","欢迎。",null,"杯子落在桌面声","IMAGE_TO_VIDEO","向前伸手拿起杯子",null,false,e.json());
        String image=VideoPromptCompiler.image(shot,true,true),video=VideoPromptCompiler.video(shot,true);
        assertTrue(image.contains("人物甲站在桌前，双手自然垂下")); assertFalse(image.contains("向前伸手拿起杯子"));
        assertTrue(image.contains("按后续动作的最大高度和宽度设计"));
        assertTrue(image.contains("当前仍只画0秒起始姿态"));
        assertTrue(image.contains("局部特写时只保障该局部"));
        assertTrue(image.contains("全部输入参考")); assertTrue(video.contains("『欢迎。』")); assertTrue(video.contains("杯子落在桌面声"));
        assertTrue(video.contains("0.5—1.7秒")); assertTrue(video.contains("禁止在生成模型内切黑白"));
        assertTrue(video.contains("不倒回上一阶段")); assertTrue(video.contains("展示杯子后放回桌面"));
    }
    @Test void narrationIsSentToSpeechAndVideoIsOnlyAskedForAmbienceWithoutLipMovement() {
        for (String kind:List.of("NARRATION","OFFSCREEN_DIALOGUE")) {
            var e=execution(List.of(new Speech("解说","alloy","独立解说原句。",0,2000,"SYNTHESIZED",kind)),List.of());
            e.validate(3000,"独立解说原句。");
            var shot=new ShotRow(1,1,1,3000,"展示杯子","独立解说原句。",null,"桌面动作音效","IMAGE_TO_VIDEO","自然地拿起杯子",null,false,e.json());
            String prompt=VideoPromptCompiler.video(shot,false);
            assertFalse(prompt.contains("独立解说原句"),"不把待配旁白再次要求视频朗读");
            assertTrue(prompt.contains("画内人物不说话")); assertTrue(prompt.contains("环境声与动作音效"));
        }
    }
    @Test void captionsWithoutSpeechDoNotBecomeSpokenVideoInstructions() {
        var e=execution(List.of(),List.of());
        var shot=new ShotRow(1,1,1,3000,"展示杯子","","仅供阅读的字幕","桌面动作音效","IMAGE_TO_VIDEO","自然地拿起杯子",null,false,e.json());
        String prompt=VideoPromptCompiler.video(shot,false);
        assertFalse(prompt.contains("仅供阅读的字幕")); assertTrue(prompt.contains("不新增对白"));
        assertEquals("仅供阅读的字幕",ComposeCommand.subtitleText(shot.subtitle(),shot.copyText()));
    }
    @Test void contentReviewNeverTurnsMissingEvidenceOrFailedChecksIntoPass() {
        var json=JsonMapper.builder().build();
        var checks=VideoQualityReport.REQUIRED.stream().sorted().map(name->new VideoQualityReport.Check(name,"PASS","已观察")).toList();
        var pass=new VideoQualityReport("PASS","动作完成",checks);
        assertEquals("PASS",VideoQualityReport.parse(json.writeValueAsString(pass),json).verdict());
        for (String result:List.of("FAIL","UNCERTAIN")) {
            var changed=checks.stream().map(c->c.name().equals("CONTINUITY") ? new VideoQualityReport.Check(c.name(),result,"衔接处姿态回跳") : c).toList();
            assertEquals(result.equals("FAIL") ? "REWORK" : "NEEDS_REVIEW",VideoQualityReport.parse(json.writeValueAsString(new VideoQualityReport("PASS","发现切点问题",changed)),json).verdict());
        }
        assertEquals("NEEDS_REVIEW",VideoQualityReport.parse("{\"verdict\":\"PASS\"}",json).verdict());
        assertEquals("NEEDS_REVIEW",VideoQualityReport.parse("文件生成成功，所以合格",json).verdict());
    }
    @Test void transcriptComparisonRejectsDifferentDialogue() {
        assertTrue(GenerationQualityService.sameSpeech("欢迎。","欢迎"));
        assertFalse(GenerationQualityService.sameSpeech("欢迎。","谢谢"));
        assertFalse(GenerationQualityService.sameSpeech("欢迎来到这里。","请看这件商品"));
    }
}
