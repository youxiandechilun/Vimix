package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.CreationStudioModels;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Offline admission checks: no model, FFmpeg, database, or live task is required. */
class StudioTargetDurationSubmissionTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private final CreationStudioMapper documents=mock(CreationStudioMapper.class);
    private final StudioCompositionMapper inputs=mock(StudioCompositionMapper.class);
    private final StudioVideoBindingService bindings=new StudioVideoBindingService(inputs,documents,json,Clock.systemUTC());

    private Map<String,Object> source() {
        var source=new LinkedHashMap<String,Object>();source.put("script","按原文起身跳舞");source.put("assets",List.of());
        source.put("settings",Map.of("aspectRatio","9:16","durationSeconds",15,"targetDurationSeconds",12,"targetDurationSourceScript",source.get("script")));
        var shots=new ArrayList<Map<String,Object>>();
        for(int index=0;index<8;index++)shots.add(Map.of("id","shot-"+index,"durationSeconds",index==5?4:6,"firstFrameAssetId",25L));
        source.put("shots",shots);return source;
    }
    private void saved(Map<String,Object> source) {
        when(documents.lock(2)).thenReturn(Optional.of(new CreationStudioModels.Row(2,3,json.writeValueAsString(source),Instant.EPOCH)));
    }
    @Test void newBoundVideoCannotBypassTargetWithAValidSingleShotInsideAnInvalidFortySixSecondDraft() {
        var source=source();saved(source);
        var input=new CreationStudioModels.MediaPlan("VIDEO","本镜原提示词","第一镜","9:16",List.of(),1,6,25L,3L,"shot-0");
        var error=assertThrows(BusinessException.class,()->bindings.capture(1,2,3L,input,Set.of()));
        assertTrue(error.getMessage().contains("46秒"));assertTrue(error.getMessage().contains("12秒"));verifyNoInteractions(inputs);
        source.put("shots",List.of(Map.of("id","shot-0","durationSeconds",6,"firstFrameAssetId",25L),Map.of("id","shot-1","durationSeconds",6)));saved(source);
        assertNotNull(bindings.capture(1,2,3L,input,Set.of()));
        source.remove("settings");source.put("settings",Map.of("aspectRatio","9:16","durationSeconds",15));
        source.put("shots",source().get("shots"));saved(source);assertNotNull(bindings.capture(1,2,3L,input,Set.of()));
    }
    @Test void plannedFirstFrameMustBeTheSavedImageAndMatchItsSource() {
        var source = source();
        var shot = new LinkedHashMap<String, Object>(Map.of("id", "shot-0", "durationSeconds", 6,
                "firstFrameDecision", Map.of("mode", "PREVIOUS_TAIL", "reason", "同机位承接"),
                "firstFrameAssetId", 25L, "firstFrameSource", "PREVIOUS_TAIL"));
        source.put("shots", List.of(shot, Map.of("id", "shot-1", "durationSeconds", 6)));
        saved(source);
        for (Long frameId : new Long[]{null, 27L}) {
            var request = new CreationStudioModels.MediaPlan("VIDEO", "本镜正文", "镜头", "9:16", List.of(), 1, 6, frameId, 3L, "shot-0");
            assertThrows(BusinessException.class, () -> bindings.capture(1,2,3L,request,Set.of()));
        }
        var request = new CreationStudioModels.MediaPlan("VIDEO", "本镜正文", "镜头", "9:16", List.of(), 1, 6, 25L, 3L, "shot-0");
        assertTrue(assertThrows(BusinessException.class, () -> bindings.capture(1,2,3L,request,Set.of()))
                .getMessage().contains("第1镜没有上一镜视频"));
        shot.put("firstFrameSource", "INVALID"); saved(source);
        assertThrows(BusinessException.class, () -> bindings.capture(1,2,3L,request,Set.of()));
        shot.put("firstFrameSource", "MANUAL"); saved(source);
        assertNotNull(bindings.capture(1,2,3L,request,Set.of()));
    }
    private StudioComposeService service(ProjectMapper projects,TaskMapper tasks,ComposeService composer) {
        var transaction=mock(TransactionTemplate.class);
        when(transaction.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        when(projects.lock(2)).thenReturn(Optional.of(new ProjectRow(2,1,null,"SAME_STYLE","NONE","项目","DRAFT",null,null,null,null,null,Instant.EPOCH,Instant.EPOCH,"STUDIO")));
        return new StudioComposeService(projects,documents,inputs,bindings,tasks,null,null,composer,transaction,json,Clock.systemUTC(),null,null,null);
    }
    @Test void newComposeRejectsTheWholeDraftBeforeResolvingMediaOrCreatingATask() {
        var source=source();saved(source);var projects=mock(ProjectMapper.class);var tasks=mock(TaskMapper.class);var composer=mock(ComposeService.class);
        when(inputs.existing(1,2,"new-compose-key")).thenReturn(Optional.empty());
        var request=new StudioComposeService.Request(3,"new-compose-key",List.of(new StudioComposeService.Item("shot-0",1L)));
        var error=assertThrows(BusinessException.class,()->service(projects,tasks,composer).compose(1,2,request));
        assertTrue(error.getMessage().contains("46秒"));assertTrue(error.getMessage().contains("12秒"));verifyNoInteractions(tasks,composer);
    }
    @Test void originalComposeReceiptRemainsReadableEvenWhenCurrentDraftWouldRejectANewRequest() {
        var source=source();saved(source);var projects=mock(ProjectMapper.class);var tasks=mock(TaskMapper.class);var composer=mock(ComposeService.class);
        var request=new StudioComposeService.Request(3,"original-compose",List.of(new StudioComposeService.Item("shot-0",1L)));
        String fingerprint=bindings.hash(Map.of("revision",3L,"items",List.of(Map.of("shotId","shot-0","candidateId",1L))));
        when(inputs.existing(1,2,"original-compose")).thenReturn(Optional.of(new StudioCompositionMapper.Input(99,1,2,"original-compose",fingerprint,3,"9:16","{}")));
        var task=mock(TaskRow.class);when(task.id()).thenReturn(99L);when(task.userId()).thenReturn(1L);when(task.projectId()).thenReturn(2L);when(task.status()).thenReturn("SUCCEEDED");
        when(tasks.find(99)).thenReturn(Optional.of(task));
        assertEquals(task,service(projects,tasks,composer).compose(1,2,request));
        verify(documents,never()).lock(anyLong());verify(composer).queue(eq(1L),eq(2L),any());
    }
}
