package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.mapper.GenerationQualityMapper.Row;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.*;
import tools.jackson.databind.json.JsonMapper;

class GenerationQualityStartStateTest {
    @TempDir Path folder;
    final Instant now=Instant.parse("2026-10-29T12:00:00Z");
    final TaskMapper tasks=mock(TaskMapper.class);
    final GenerationQualityMapper quality=mock(GenerationQualityMapper.class);
    final AgentUnitService units=mock(AgentUnitService.class);
    final GenerationInputMapper inputs=mock(GenerationInputMapper.class);
    final StorageService storage=mock(StorageService.class);
    final VideoQualityMedia media=mock(VideoQualityMedia.class);
    final ModelCatalogService models=mock(ModelCatalogService.class);
    final TaskCreationService creation=mock(TaskCreationService.class);
    final ProjectMapper projects=mock(ProjectMapper.class);
    final BillingService billing=mock(BillingService.class);
    GenerationQualityService service;
    TaskRow parent,child;
    StepRow step;

    @BeforeEach void setup() throws Exception {
        var json=JsonMapper.builder().build();var props=mock(VimixProperties.class);when(props.dataPath()).thenReturn(folder);
        var tx=mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        service=new GenerationQualityService(quality,inputs,tasks,storage,mock(TranscriptService.class),media,models,billing,
                creation,units,projects,mock(MediaTaskCompletionService.class),tx,props,json,Clock.fixed(now,ZoneOffset.UTC));
        ReflectionTestUtils.setField(service,"plans",mock(PlanService.class));
        var source=mock(SourceAudioStrategy.class);ReflectionTestUtils.setField(service,"sourceAudio",source);
        parent=new TaskRow(100,7,3L,null,"GENERATE","RUNNING","parent",4L,null,null,null,null,1,2,null,null,null,null,false,now,now);
        child=new TaskRow(200,7,3L,null,"VIDEO_REVIEW","QUEUED","child",4L,null,44L,21L,5L,0,1,null,null,null,null,false,now,now);
        step=new StepRow(110,100,1,"VIDEO",11L,"SUCCEEDED","model:20",null,null,null,now,now);
        var policy=new GenerationPlanner.ReviewQuote(21,"验收",5,2_000_000,1,2_000_000,"high","frozen",false);
        when(quality.find(110)).thenReturn(Optional.of(new Row(110,100,7,44,21,json.writeValueAsString(policy),null,"PENDING",null,now,now)));
        when(quality.start(110,200,now)).thenReturn(1);
        when(tasks.find(100)).thenReturn(Optional.of(parent));when(tasks.find(200)).thenReturn(Optional.of(child));when(tasks.steps(100)).thenReturn(List.of(step));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(new CandidateRow(90,7,3,100,110L,1,"VIDEO","片段",80L,null,"AVAILABLE",false,false,now,now.plusSeconds(3600))));
        var object=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",720,1280,3000L,now);
        when(storage.object(80)).thenReturn(object);when(storage.path(object)).thenReturn(folder.resolve("video.mp4"));
        var execution=new VideoExecution("REBUILD","室内","中景","站立","站立","点头",false,List.of(),List.of(),List.of());
        when(inputs.find(110)).thenReturn(Optional.of(new InputRow(110,"VIDEOS",20,"冻结请求",3000,1,null,null,null,"[]",now,null,"DIRECT","9:16",execution.json())));
        when(source.finalAudioEvidence(eq(parent),eq(step),any(),any())).thenReturn("保留已确认参考原声");
        var frame=folder.resolve("frame.png");ImageIO.write(new BufferedImage(3,3,BufferedImage.TYPE_INT_RGB),"png",frame.toFile());
        when(media.frame(any(),any(),anyString(),anyDouble(),anyBoolean())).thenReturn(frame);
        when(media.image(any(),anyString())).thenReturn(new UnitImage("evidence","image/png","AA=="));
        when(models.model(21)).thenReturn(mock(ModelRow.class));
        var project=mock(ProjectRow.class);when(project.userId()).thenReturn(7L);when(projects.lock(3)).thenReturn(Optional.of(project));
        doAnswer(call->{((GeneratedId)call.getArgument(0)).setId(200L);return null;}).when(creation).create(any(),any(),any());
    }

    @Test void acceptedHostStartMovesOnlyTheQueuedBusinessTaskToRunning() {
        when(units.start(any())).thenReturn("review-unit");
        assertFalse(service.advance(parent,step));
        var order=inOrder(units,tasks);order.verify(units).start(any());order.verify(tasks).claimQueued(200,now);
        verify(tasks,never()).updateStatus(eq(200L),anyString(),any(),any(),any());
    }

    @Test void aFastCompletionCanWinTheQueuedCasWithoutBeingWrittenBackToRunning() {
        when(units.start(any())).thenReturn("already-completed-unit");when(tasks.claimQueued(200,now)).thenReturn(0);
        assertFalse(service.advance(parent,step));verify(tasks).claimQueued(200,now);
        verify(tasks,never()).updateStatus(eq(200L),anyString(),any(),any(),any());
    }

    @Test void failedHostStartIsNotShownAsRunningAndDoesNotStartAnotherUnit() {
        when(units.start(any())).thenThrow(new IllegalStateException("host unavailable"));
        assertFalse(service.advance(parent,step));verify(units,times(1)).start(any());
        verify(tasks,never()).claimQueued(anyLong(),any());
    }
}
