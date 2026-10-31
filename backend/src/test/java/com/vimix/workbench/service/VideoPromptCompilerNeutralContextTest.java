package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.VideoExecution.Continuity;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class VideoPromptCompilerNeutralContextTest {
    private static final String ROOM="有日常陈设的居家空间";
    private static final String TARGET="本镜已绑定的场景参考图（素材42）";

    private VideoExecution execution(String from,String to,String route) {
        return new VideoExecution("REBUILD",from,"固定宽取景，抬身与手臂全程入画","人物前倾，双脚在起点",
                "前倾靠近镜头，双手未抓袖","后退站稳，左手夹住右袖布边，右臂下垂握拳",true,List.of(),List.of(),
                List.of("唯一在验收中指定：肘部保持伸直，右拳停在髋侧；4.01—4.40秒保持，不以举拳替代。"),
                new Continuity("TRAVEL",from,to,route,"腾出动作所需空间","2.01秒接触袖口，4.40秒完成并保持",null));
    }

    private ShotRow shot(VideoExecution execution,String motion) {
        return new ShotRow(1,59,1,4400,"人物在"+execution.scene()+"内前倾，双手自然下放",null,null,
                "原参考音轨源0—4400ms对应项目0—4400ms","IMAGE_TO_VIDEO",motion,"参考物理镜头1：0—8.03秒",false,execution.json());
    }

    @Test void sameRoomTravelProjectsOnlyExactOldLabelsAndPreservesAllMotionAndUniqueAcceptance() {
        String route=ROOM+"镜前起点→两次向后落脚→同一房间后方展示位置";
        var execution=execution(ROOM,ROOM,route);
        String frozen=execution.json();
        String motion="0—1.55秒实际后退并抬身；1.55—2.01秒抓右袖；2.01—4.40秒左手提袖，右臂保持下垂。";
        var shot=shot(execution,motion);
        for(String original:List.of(VideoPromptCompiler.image(shot,true,false),VideoPromptCompiler.video(shot,false))) {
            String compiled=VideoPromptCompiler.sceneReplacement(original,execution,List.of(42L));
            assertFalse(compiled.contains(ROOM),"内部TRAVEL不能把被替换的旧房间重新当外观要求");
            assertTrue(compiled.endsWith(original.replace(ROOM,TARGET)),"除明确旧地点标签外，正文必须逐字保留");
        }
        String video=VideoPromptCompiler.sceneReplacement(VideoPromptCompiler.video(shot,false),execution,List.of(42L));
        assertTrue(video.contains(motion));
        assertTrue(video.contains("实际起点："+TARGET));assertTrue(video.contains("实际终点："+TARGET));
        assertTrue(video.contains("可见行进路径："+route.replace(ROOM,TARGET)));
        assertTrue(video.contains("内容验收点："+execution.acceptance().get(0)),"不能丢掉只在验收字段出现的关节及时间约束");
        assertTrue(video.contains("源0—4400ms对应项目0—4400ms"));assertEquals(frozen,execution.json());
        assertEquals(4400,shot.durationMs());assertEquals("参考物理镜头1：0—8.03秒",shot.sourceRange());
    }

    @Test void crossingDifferentRoomsKeepsBothEndpointsRouteAndTimeTextExactly() {
        var execution=execution("门外走廊","门内工作室","从走廊起点向前两步→跨过门槛→工作室靠窗位置，2.01秒仍在途中");
        var shot=shot(execution,"0—4.40秒实际跨过门槛，不借重建首帧跳到目的地。");
        for(String original:List.of(VideoPromptCompiler.image(shot,true,true),VideoPromptCompiler.video(shot,true))) {
            String compiled=VideoPromptCompiler.sceneReplacement(original,execution,List.of(42L));
            assertTrue(compiled.endsWith(original),"真实跨场景移动只能增加外观优先级，不能改写端点、路径或时码");
        }
        String compiled=VideoPromptCompiler.sceneReplacement(VideoPromptCompiler.video(shot,true),execution,List.of(42L));
        assertTrue(compiled.contains("实际起点：门外走廊"));assertTrue(compiled.contains("实际终点：门内工作室"));
        assertTrue(compiled.contains(execution.continuity().route()));
        assertTrue(compiled.contains(execution.acceptance().get(0)));
    }

    @Test void neutralRulesStillRequireActualPosePathAndCausalResultsWithoutInventingCombat() {
        var execution=execution(ROOM,ROOM,"起点→后退两步→终点");
        var ordinary=shot(execution,"抬身后退，左手抓住布边，右臂自然下垂。");
        String prompt=VideoPromptCompiler.video(ordinary,true);
        for(String unrelated:List.of("剑路","接招","受伤","落败"))assertFalse(prompt.contains(unrelated));
        assertTrue(prompt.contains("真实站位、肢体姿态、持物关系和运动阶段"));
        assertTrue(prompt.contains("不重演已经完成的动作"));
        assertTrue(prompt.contains("这不允许省略本镜要求的行进路径、关键动作或结果，也不能改写本镜目标"));
        assertTrue(prompt.contains("状态变化和物品位置或归属的改变必须有画面中的起因和动作"));
        assertTrue(prompt.contains("不能靠下一镜突然换姿态宣告结果"));
        assertEquals(prompt,VideoPromptCompiler.continuationPrompt(prompt));
        String image=VideoPromptCompiler.image(ordinary,true,true);
        assertTrue(image.contains("按后续动作的最大高度和宽度设计"));
        assertTrue(image.contains("有意拍手臂等局部特写时只保障该局部"));
        String authored="用户明确要求剑路保持连续、接招后后退，受伤与落败需有动作起因。";
        assertTrue(VideoPromptCompiler.video(shot(execution,authored),true).startsWith(authored),"中性规则不能删除用户确实要求的战斗内容");
    }
}
