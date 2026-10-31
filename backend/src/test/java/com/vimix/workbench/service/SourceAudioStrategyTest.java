package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.model.AnalysisModels.*;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.mapper.AudioMapper;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.web.*;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.SourceAudioStrategyMapper;
import com.vimix.workbench.mapper.SourceAudioStrategyMapper.Row;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;

class SourceAudioStrategyTest {
    final SourceAudioStrategyMapper mapper=mock(SourceAudioStrategyMapper.class);
    final ElementCanvasService canvas=mock(ElementCanvasService.class);
    final ReferenceService references=mock(ReferenceService.class);
    final StorageService storage=mock(StorageService.class);
    final AudioTimelineService audio=mock(AudioTimelineService.class);
    final AudioMapper timelines=mock(AudioMapper.class);
    final VideoQualityMedia media=mock(VideoQualityMedia.class);
    final TranscriptService transcripts=mock(TranscriptService.class);
    final PlanService plans=mock(PlanService.class);
    final Instant now=Instant.parse("2026-10-29T00:00:00Z");
    final JsonMapper json=JsonMapper.builder().build();
    final AtomicReference<Row> saved=new AtomicReference<>();
    final Map<Long,Row> rows=new HashMap<>();
    SourceAudioStrategy service;
    final ShotRow first=new ShotRow(11,40,1,2000,"站立","",null,null,"DIRECT","动作",null,false,new VideoExecution("REBUILD","室内","中景","站立","站立","点头",true,List.of(),List.of(),List.of()).json());
    final ShotRow second=new ShotRow(12,40,2,2000,"离开","",null,null,"DIRECT","动作",null,false,first.executionJson());
    final List<ShotRow> shots=List.of(first,second);
    final ObjectRow original=new ObjectRow(80,7,"REFERENCE","a".repeat(64),100,"video/mp4","reference/source.mp4",720,1280,4000L,now);
    final TaskRow task=new TaskRow(100,7,3L,null,"GENERATE","RUNNING","test",40L,null,null,null,null,0,2,null,null,null,null,false,now,now);
    final StepRow video=new StepRow(110,100,1,"VIDEO",11L,"SUCCEEDED",null,null,null,null,now,now);
    @BeforeEach void fixture(){
        service=new SourceAudioStrategy(mapper,canvas,references,storage,audio,timelines,media,transcripts,plans,json,Clock.fixed(now,ZoneOffset.UTC));
        when(mapper.insert(any(),any())).thenAnswer(c->{var row=c.getArgument(0,Row.class);saved.set(row);rows.put(row.taskId(),row);return 1;});
        when(mapper.find(eq(7L),anyLong())).thenAnswer(c->Optional.ofNullable(rows.get(c.getArgument(1,Long.class))));
        when(timelines.settings(3)).thenReturn(Optional.empty());when(timelines.tracks(3)).thenReturn(List.of());
        when(canvas.effectiveBindings(7,3)).thenReturn(List.of());when(canvas.view(7,3)).thenReturn(view("KEEP",null));
        var reference=mock(ReferenceRow.class);when(reference.userId()).thenReturn(7L);when(reference.id()).thenReturn(23L);when(reference.mediaStatus()).thenReturn("FETCHED");when(reference.mediaObjectId()).thenReturn(80L);
        when(references.get(7,23)).thenReturn(reference);when(storage.object(80)).thenReturn(original);when(storage.exists(original)).thenReturn(true);when(storage.path(original)).thenReturn(Path.of("reference/source.mp4"));when(media.hasAudio(any())).thenReturn(true);
        var detail=mock(PlanService.PlanDetail.class);when(detail.shots()).thenReturn(shots);when(plans.detail(7,40)).thenReturn(detail);
    }
    ElementCanvasService.CanvasView view(String action,ElementCanvasService.Replacement replacement){
        return new ElementCanvasService.CanvasView(3,"项目","REFERENCE","REFERENCE",23L,"参考",4000L,null,null,null,null,List.of(),
            List.of(new ElementCanvasService.ElementView(new VideoElement("M1","MUSIC","原曲","音乐",List.of(1,2),null,null,"原视频"),action,replacement,false)),"rev",null,List.of());
    }
    @Test void confirmedOriginalSoundProofAndCompositionUseIdenticalPinnedObjectAndWindow(){
        service.freeze(7,3,100,40,shots);assertEquals("REFERENCE_ORIGINAL",saved.get().mode());assertEquals(80,saved.get().sourceObjectId());
        String proof=service.finalAudioEvidence(task,video,VideoExecution.read(first.executionJson()),"");
        assertTrue(proof.contains("音量严格为0"));assertTrue(proof.contains("项目区间0—2000ms"));assertTrue(proof.contains(original.sha256()));
        var mix=service.frozenMix(task,200);assertEquals(0,mix.originalVolume());assertEquals(1,mix.tracks().size());
        var track=mix.tracks().getFirst();assertEquals("REFERENCE_ORIGINAL",track.kind());assertEquals(4000,track.sourceEndMs());assertEquals(4000,track.projectEndMs());assertEquals(1,track.volume());assertFalse(track.loop());
        verify(audio).pin(100,80);verify(audio).pin(200,80);verifyNoInteractions(transcripts);
    }
    @Test void aSoundChangeOrNewManualTimelineCannotReuseTheOldSuccessfulAudioProof(){
        service.freeze(7,3,100,40,shots);when(canvas.view(7,3)).thenReturn(view("REMOVE",null));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.frozenMix(task,200)).code());
        when(canvas.view(7,3)).thenReturn(view("REPLACE",new ElementCanvasService.Replacement("TEXT",null,"提示",null,null,"替换音乐",List.of())));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.finalAudioEvidence(task,video,VideoExecution.read(first.executionJson()),"")).code());
        verify(audio,never()).pin(eq(200L),anyLong());
    }
    @Test void newSyntheticSpeechAndExplicitSoundRemovalNeverSelectOriginalTrack(){
        when(canvas.view(7,3)).thenReturn(view("REMOVE",null));service.freeze(7,3,100,40,shots);assertEquals("GENERATED_NATIVE",saved.get().mode());
        assertNull(service.finalAudioEvidence(task,video,VideoExecution.read(first.executionJson()),""));assertNull(service.frozenMix(task,200));verifyNoInteractions(audio);
        when(canvas.view(7,3)).thenReturn(view("KEEP",null));
        var cue=new VideoExecution.Speech("旁白","alloy","你好",0,2000,"SYNTHESIZED","NARRATION");
        var execution=new VideoExecution("REBUILD","室内","中景","站立","站立","点头",true,List.of(cue),List.of(),List.of());
        var synthetic=new ShotRow(11,40,1,2000,"站立","你好",null,null,"DIRECT","动作",null,false,execution.json());
        service.freeze(7,3,100,40,List.of(synthetic));assertEquals("GENERATED_NATIVE",saved.get().mode());verifyNoInteractions(audio);
    }
    @Test void anExplicitManualTimelineAlwaysHasPriorityAndChangingItInvalidatesFrozenEvidence(){
        service.freeze(7,3,100,40,shots);
        when(timelines.settings(3)).thenReturn(Optional.of(new com.vimix.audio.model.AudioModels.SettingsRow(3,1,.7)));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.frozenMix(task,200)).code());
        service.freeze(7,3,101,40,shots);assertEquals("GENERATED_NATIVE",saved.get().mode());verify(audio,never()).pin(eq(101L),anyLong());
    }
    @Test void originalWordsStillRequireRealSourceAsrAndCannotPassAMismatch(){
        service.freeze(7,3,100,40,shots);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(4000L),isNull())).thenReturn(new TranscriptService.Transcript(true,"zh",List.of(new TranscriptSegment(.1,1.8,"再见","实际"),new TranscriptSegment(2.1,3.8,"下一镜","实际")),"本机"));
        assertThrows(SourceAudioStrategy.AudioMismatch.class,()->service.finalAudioEvidence(task,video,VideoExecution.read(first.executionJson()),"你好"));
        assertTrue(service.finalAudioEvidence(task,video,VideoExecution.read(first.executionJson()),"再见").contains("实际转写核对通过"));
        verify(transcripts,times(2)).transcribe(eq(7L),eq(80L),eq(Path.of("reference/source.mp4")),eq(true),eq(4000L),isNull());
    }
    @Test void foreignSourceOrChangedHashCanNeverBePinnedOrClaimedAsTheSameSoundtrack(){
        when(storage.object(80)).thenReturn(new ObjectRow(80,8,"REFERENCE",original.sha256(),100,"video/mp4","reference/source.mp4",720,1280,4000L,now));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.freeze(7,3,100,40,shots)).code());verifyNoInteractions(audio);
        when(storage.object(80)).thenReturn(original);service.freeze(7,3,100,40,shots);
        var changed=new ObjectRow(80,7,"REFERENCE","b".repeat(64),100,"video/mp4","reference/source.mp4",720,1280,4000L,now);when(storage.object(80)).thenReturn(changed);when(storage.exists(changed)).thenReturn(true);
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.frozenMix(task,200)).code());verify(audio,never()).pin(eq(200L),anyLong());
    }
    @Test void automaticReworkInheritsSameFrozenProofButDifferentOwnerCannot(){
        service.freeze(7,3,100,40,shots);var row=saved.get();
        var child=new TaskRow(101,7,3L,null,"GENERATE","RUNNING","child",40L,null,null,null,null,0,2,null,null,null,null,false,now,now);
        service.inherit(task,child);assertEquals(101,saved.get().taskId());assertEquals(row.sourceObjectId(),saved.get().sourceObjectId());assertEquals(row.windowsJson(),saved.get().windowsJson());verify(audio).pin(101,80);
        var foreign=new TaskRow(102,8,3L,null,"GENERATE","RUNNING","foreign",40L,null,null,null,null,0,2,null,null,null,null,false,now,now);
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.inherit(task,foreign)).code());
    }
    @Test void reworkCanRegroupShotsButKeepsTheSameGlobalObjectAndItsNewShotWindows(){
        service.freeze(7,3,100,40,shots);
        var regrouped=new ShotRow(21,41,1,4000,"完整动作","",null,null,"DIRECT","动作",null,false,first.executionJson());
        var detail=mock(PlanService.PlanDetail.class);when(detail.shots()).thenReturn(List.of(regrouped));when(plans.detail(7,41)).thenReturn(detail);
        var child=new TaskRow(101,7,3L,null,"GENERATE","RUNNING","child",41L,null,null,null,null,0,1,null,null,null,null,false,now,now);
        service.freeze(7,3,101,41,List.of(regrouped));var before=rows.get(101L);service.inherit(task,child);
        assertEquals(before,rows.get(101L));assertEquals(4000,json.readTree(before.windowsJson()).path("21").get(1).asInt());assertFalse(json.readTree(before.windowsJson()).has("11"));
        var shortShot=new ShotRow(21,41,1,3000,"短了","",null,null,"DIRECT","动作",null,false,first.executionJson());when(detail.shots()).thenReturn(List.of(shortShot));
        service.freeze(7,3,101,41,List.of(shortShot));assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.inherit(task,child)).code());
    }
}
