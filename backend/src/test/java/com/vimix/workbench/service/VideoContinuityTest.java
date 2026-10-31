package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.VideoExecution.Continuity;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class VideoContinuityTest {
    private VideoExecution execution(String type,String from,String to,String route,String reason) {
        return new VideoExecution("CONTINUE",from,"同轴跟拍","仍在起点","起点站位","终点站位",true,
                List.of(),List.of(),List.of("实际完成路径"),new Continuity(type,from,to,route,"前镜结束交锋","抵达后停步",reason));
    }
    private ShotRow shot(int number,VideoExecution e) {
        return new ShotRow(number,1,number,5000,"走向回廊","",null,"脚步声","IMAGE_TO_VIDEO","正常速度行走",null,false,e.json());
    }
    @Test void crossingPlacesNeedsAPathRatherThanOnlyAnotherSceneName() {
        assertThrows(BusinessException.class,()->execution("DIRECT","剑坪","回廊","",null).validate(5000,""));
        assertThrows(BusinessException.class,()->execution("TRAVEL","剑坪","回廊","",null).validate(5000,""));
        assertDoesNotThrow(()->execution("TRAVEL","剑坪","回廊","石台→相连石阶→回廊入口",null).validate(5000,""));
    }
    @Test void rebuildingAFrameCannotInventTheMissingJourney() {
        var a=shot(1,execution("DIRECT","剑坪","剑坪","",null));
        var b=shot(2,execution("DIRECT","回廊","回廊","",null));
        assertEquals(1,VideoContinuity.blockers(List.of(b,a)).size());
    }
    @Test void arrivalBridgesTheNextSceneAndAllowsAnExplicitNewCamera() {
        var a=shot(1,execution("DIRECT","剑坪","剑坪","",null));
        var b=shot(2,execution("TRAVEL","剑坪","回廊","从石阶走过门槛进入回廊",null));
        var c=shot(3,execution("CUT","回廊","回廊","","前镜已走过门槛，在相同站位换为回廊近景"));
        assertTrue(VideoContinuity.blockers(List.of(c,a,b)).isEmpty());
    }
    @Test void anIntentionalMontageDoesNotForceEveryVideoToWalkBetweenLocations() {
        var a=shot(1,execution("DIRECT","家中","家中","",null));
        var b=shot(2,execution("CUT","办公室","办公室","","用户要求次日办公室的时间跳跃"));
        assertTrue(VideoContinuity.blockers(List.of(a,b)).isEmpty());
        assertThrows(BusinessException.class,()->execution("CUT","办公室","办公室","","").validate(5000,""));
    }
    @Test void travelImagesStartAtDepartureAndVideoRequestsContainThePhysicalRoute() {
        var e=execution("TRAVEL","剑坪","回廊","石台→石阶→门槛",null);
        assertEquals(e,VideoExecution.read(e.validate(5000,"").json()));
        String image=VideoPromptCompiler.image(shot(1,e),true,true);
        String video=VideoPromptCompiler.video(shot(1,e),true);
        assertTrue(image.contains("首帧所在场景：剑坪"));
        assertFalse(image.contains("首帧所在场景：回廊"));
        assertTrue(image.contains("保留已经发生的动作结果、实际地点"));
        assertTrue(video.contains("石台→石阶→门槛"));
        assertTrue(video.contains("实际终点：回廊"));
        assertTrue(video.contains("动作起因：前镜结束交锋"));
    }
    @Test void sceneReplacementPreservesTravelEndpointsActualPathAndAcceptance() {
        var e=execution("TRAVEL","剑坪","回廊","石台→石阶→门槛",null);
        String original=VideoPromptCompiler.video(shot(1,e),true);
        String compiled=VideoPromptCompiler.sceneReplacement(original,e,List.of(42L));
        assertTrue(compiled.contains("【用户已替换本镜场景】"));
        assertTrue(compiled.endsWith(original),"行进镜头保留各个叙事地点与实际路径，仅明确参考外观的优先级");
        assertTrue(compiled.contains("实际起点：剑坪"));assertTrue(compiled.contains("实际终点：回廊"));
        assertTrue(compiled.contains("石台→石阶→门槛"));assertTrue(compiled.contains("内容验收点：实际完成路径"));
        assertEquals(original,VideoPromptCompiler.sceneReplacement(original,e,List.of()));
    }
    @Test void historicalFrozenExecutionsRemainReadableWithoutTheNewContract() {
        var old=new VideoExecution("REBUILD","旧场景","旧机位","站立","站立","离开",true,List.of(),List.of(),List.of());
        String legacy=old.json().replace(",\"continuity\":null","");
        var read=VideoExecution.read(legacy);
        assertNull(read.continuity());
        assertDoesNotThrow(()->read.validate(5000,""));
        assertTrue(VideoContinuity.blockers(List.of(shot(1,read))).isEmpty());
    }
    @Test void aContinuedVideoHonoursTheActualFrameWithoutMutatingTheOriginalPlan() {
        var e=execution("DIRECT","剑坪","剑坪","",null);
        String frozen=e.json();
        String prompt=VideoPromptCompiler.video(shot(2,e),true);
        assertTrue(prompt.contains("输入图是已经交付的真实0秒状态"));
        assertTrue(prompt.endsWith("不能改写本镜目标。"));
        assertEquals(frozen,e.json());
        assertEquals(prompt,VideoPromptCompiler.continuationPrompt(prompt),"多次续跑不重复叠加规则");
        assertFalse(VideoPromptCompiler.video(shot(1,e),false).contains("【实际末帧优先】"),"新首帧不冒充末帧续接");
    }
    @Test void explicitTimeCutsCanEstablishTheNewLocationWithoutBeingForcedToWalkThere() {
        var e=execution("CUT","办公室","办公室","","用户要求次日办公室的时间跳跃");
        String image=VideoPromptCompiler.image(shot(2,e),true,true);
        assertTrue(image.contains("首帧所在场景：办公室"));
        assertTrue(image.contains("明确切镜依据：用户要求次日办公室的时间跳跃"));
        assertFalse(image.contains("保留已经发生的动作结果、实际地点"),"明确跳时不能又强制保留旧地点");
    }
}
