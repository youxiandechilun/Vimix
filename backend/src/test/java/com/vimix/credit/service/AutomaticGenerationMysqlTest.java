package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.service.AutomaticVideoService;
import com.vimix.workbench.service.CandidateMediaAccess;
import com.vimix.workbench.service.CandidateService;
import com.vimix.workbench.service.ComposeService;
import com.vimix.workbench.service.ElementCanvasService;
import com.vimix.workbench.service.GenerationInputService;
import com.vimix.workbench.service.GenerationPlanner;
import com.vimix.workbench.service.GenerationReviewService;
import com.vimix.workbench.service.GenerationRunner;
import com.vimix.workbench.service.GenerationService;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import com.vimix.workbench.service.MediaTaskCompletionService;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 随机私有 MySQL + 真 FFmpeg/存储/合成；供应商边界仅返回本机彩色样片，零外部调用。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticGenerationMysqlTest extends SdkBillingMysqlFixture {
    @TempDir static Path root;
    private final Clock clock = Clock.systemUTC();
    private final JsonMapper json = JsonMapper.builder().build();
    private VimixProperties properties;
    private StorageService storage;
    private CandidateMediaAccess media;
    private AssetService assets;
    private GenerationInputService inputs;
    private GenerationReviewService review;
    private GenerationPlanner planner;
    private PlanService plans;
    private GenerationRunner queuedRunner;
    private GenerationService generation;

    @org.junit.jupiter.api.Test
    void manuallyGeneratedVideosKeepTheirOwnNarrationInTheFinalComposition() throws Exception {
        Fixture f=project("16:9");
        configureSpeechFixture();
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","中景","展示杯子","站立","拿起杯子",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("旁白","alloy","你好。",0,1000,"SYNTHESIZED","NARRATION")),List.of(),List.of());
        var shots=detail(f).shots().stream().map(s->new ShotRow(s.id(),s.planVersionId(),s.shotNo(),s.durationMs(),s.visual(),"你好。",null,null,s.generationMethod(),s.prompt(),null,false,execution.json())).toList();
        when(plans.detail(f.user(),f.plan())).thenAnswer(call->new PlanDetail(detail(f).plan(),shots,Map.of()));
        var adapter=new LocalSamples();
        var completion=new MediaTaskCompletionService(tasks,projects,billing,inputs,mock(AdminAuthService.class),new TransactionTemplate(manager),clock,new MediaRecoveryProperties(5,5));
        var actual=new GenerationRunner(tasks,projects,plans,generationInputs,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,clock,completion,new VideoFramePreparation(properties));
        var submission=generation(actual);
        var imageQuote=submission.quote(f.user(),f.plan(),199L,299L,"IMAGES");
        var imageTask=submission.confirm(f.user(),f.plan(),new ConfirmRequest("manual-images-audio",199L,299L,imageQuote.totalMicro(),"IMAGES",null));
        var selections=tasks.candidatesByTask(imageTask.id()).stream().map(c->new GenerationReviewService.ImageSelection(shots.get(c.shotNo()-1).id(),c.id())).toList();
        for (var selection:selections) review.select(f.user(),selection.candidateId(),true);
        var videoQuote=submission.quote(f.user(),f.plan(),199L,299L,"VIDEOS");
        assertEquals(List.of("SPEECH","VIDEO","SPEECH","VIDEO"),videoQuote.units().stream().map(GenerationPlanner.UnitPlan::stepType).toList());
        var videoTask=submission.confirm(f.user(),f.plan(),new ConfirmRequest("manual-videos-audio",199L,299L,videoQuote.totalMicro(),"VIDEOS",selections,null,399L));
        assertEquals("SUCCEEDED",tasks.find(videoTask.id()).orElseThrow().status()); assertEquals(2,adapter.speeches);
        sql("UPDATE candidate SET selected_for_compose=1 WHERE task_id="+videoTask.id()+" AND kind='VIDEO'");
        when(plans.versions(f.user(),f.plan())).thenReturn(List.of(detail(f).plan()));
        when(plans.planRow(f.plan())).thenAnswer(call->detail(f).plan());
        var candidateService=new CandidateService(tasks,projects,null,plans,null,null,null,storage,properties,clock,media,generationReviews,mock(com.vimix.workbench.mapper.CandidateUsageMapper.class));
        var canvas=mock(ElementCanvasService.class); when(canvas.effectiveBindings(f.user(),f.plan())).thenReturn(List.of());
        var audio=mock(AudioTimelineService.class);
        var compose=new ComposeService(plans,candidateService,tasks,projects,storage,properties,Runnable::run,json,clock,canvas,assets,taskCreation(),audio,new TransactionTemplate(manager));
        org.springframework.test.util.ReflectionTestUtils.setField(compose,"generationInputs",generationInputs);
        var result=compose.compose(f.user(),f.plan(),"manual-with-delivered-voice"); assertEquals("SUCCEEDED",tasks.find(result.id()).orElseThrow().status());
        var candidate=tasks.candidatesByTask(result.id()).getFirst(); Path output=storage.path(storage.object(candidate.objectId()));
        Path pcm=Files.createTempFile(root,"manual-voice-",".pcm");
        try {
            command(List.of("ffmpeg","-v","error","-y","-i",output.toString(),"-vn","-ac","1","-ar","8000","-f","s16le",pcm.toString()));
            byte[] bytes=Files.readAllBytes(pcm);
            for (double start:List.of(.1,1.1)) {
                double sum=0; int begin=(int)(start*8000),count=1600;
                for (int i=begin;i<begin+count;i++) { short sample=(short)((bytes[2*i]&255)|(bytes[2*i+1]<<8)); double value=sample/32768.0; sum+=value*value; }
                assertTrue(Math.sqrt(sum/count)>.02,"每镜已交付配音必须真实混入成片");
            }
        } finally { Files.deleteIfExists(pcm); }
        assertEquals(1_000_000-imageQuote.totalMicro()-videoQuote.totalMicro(),credits.account(f.user()).orElseThrow().balanceMicro());
        assertEquals(0,credits.account(f.user()).orElseThrow().reservedMicro());
    }

    @org.junit.jupiter.api.Test
    void overlongSpeechIsKeptButStopsBeforeAnyImageOrVideoSubmission() {
        Fixture f=project("16:9"); configureSpeechFixture();
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","中景","站立","站立","点头",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("旁白","alloy","你好。",0,1000,"SYNTHESIZED","NARRATION")),List.of(),List.of());
        var shots=detail(f).shots().stream().map(s->new ShotRow(s.id(),s.planVersionId(),s.shotNo(),s.durationMs(),s.visual(),"你好。",null,null,s.generationMethod(),s.prompt(),null,false,execution.json())).toList();
        when(plans.detail(f.user(),f.plan())).thenAnswer(call->new PlanDetail(detail(f).plan(),shots,Map.of()));
        var adapter=new LocalSamples(); adapter.speechSeconds=1.6;
        var completion=new MediaTaskCompletionService(tasks,projects,billing,inputs,mock(AdminAuthService.class),new TransactionTemplate(manager),clock,new MediaRecoveryProperties(5,5));
        var actual=new GenerationRunner(tasks,projects,plans,generationInputs,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,clock,completion,new VideoFramePreparation(properties));
        var submission=generation(actual); var quote=submission.quote(f.user(),f.plan(),199L,299L,"SMART");
        assertEquals("SPEECH",quote.units().getFirst().stepType());
        var task=submission.confirm(f.user(),f.plan(),new ConfirmRequest("speech-before-paid-media",199L,299L,quote.totalMicro(),"SMART",null,null,399L));
        assertEquals(1,adapter.speeches); assertEquals(0,adapter.images); assertEquals(0,adapter.videos);
        assertEquals("PARTIAL",tasks.find(task.id()).orElseThrow().status()); assertEquals("AUDIO_TIMING_BLOCKED",tasks.find(task.id()).orElseThrow().errorCode());
        var candidates=tasks.candidatesByTask(task.id()); assertEquals(1,candidates.size()); assertEquals("AUDIO",candidates.getFirst().kind());
        assertTrue(storage.object(candidates.getFirst().objectId()).durationMs()>1000);
        assertEquals(999000,credits.account(f.user()).orElseThrow().balanceMicro(),"只结算实际交付的配音，所有图片视频均未提交");
        assertEquals(0,credits.account(f.user()).orElseThrow().reservedMicro());
    }

    @ParameterizedTest @ValueSource(strings={"CONTINUOUS","AUTO"})
    void nextReviewIncludesThePreviousClipsActualEndingMotionAndTheEffectiveTransition(String mode) throws Exception {
        Fixture f=project("16:9"); var tx=new TransactionTemplate(manager);
        var preset=new com.vimix.workbench.model.VideoExecution("CONTINUE","工作室","中景","站在桌前","站立","点头",false,List.of(),List.of(),List.of("人物保持一致"));
        var frozenShots=detail(f).shots().stream().map(s->new ShotRow(s.id(),s.planVersionId(),s.shotNo(),s.durationMs(),s.visual(),null,s.subtitle(),s.audioNote(),s.generationMethod(),s.prompt(),s.sourceRange(),false,preset.json())).toList();
        when(plans.detail(f.user(),f.plan())).thenAnswer(call->new PlanDetail(detail(f).plan(),frozenShots,Map.of()));
        var policy=mock(com.vimix.workbench.service.GenerationQualityPolicy.class);
        var cap=new GenerationPlanner.ReviewQuote(99,"本机验收测试",99,1000,2,2000,"high","boundary-fixture",false);
        when(policy.quote(eq(f.user()),eq(f.plan()),eq(2),anyList())).thenReturn(cap);
        org.springframework.test.util.ReflectionTestUtils.setField(planner,"qualityPolicy",policy);
        try {
            var adapter=new LocalSamples();
            var completion=new MediaTaskCompletionService(tasks,projects,billing,inputs,mock(AdminAuthService.class),tx,clock,new MediaRecoveryProperties(5,5));
            org.springframework.test.util.ReflectionTestUtils.setField(completion,"quality",generationQuality);
            var actualRunner=new GenerationRunner(tasks,projects,plans,generationInputs,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,clock,completion,new VideoFramePreparation(properties));
            var asr=mock(com.vimix.analysis.service.TranscriptService.class);
            when(asr.transcribe(anyLong(),anyLong(),any(),anyBoolean(),any(),isNull())).thenReturn(new com.vimix.analysis.service.TranscriptService.Transcript(true,"zh",List.of(),"本机测试"));
            var sdk=mock(com.vimix.agent.service.AgentUnitService.class);
            var gate=new com.vimix.workbench.service.GenerationQualityService(generationQuality,generationInputs,tasks,storage,asr,new com.vimix.workbench.service.VideoQualityMedia(properties),catalog,billing,taskCreation(),sdk,projects,completion,tx,properties,json,clock);
            org.springframework.test.util.ReflectionTestUtils.setField(gate,"runner",actualRunner);
            org.springframework.test.util.ReflectionTestUtils.setField(gate,"plans",plans);
            org.springframework.test.util.ReflectionTestUtils.setField(actualRunner,"quality",gate);
            var submission=generation(actualRunner); org.springframework.test.util.ReflectionTestUtils.setField(submission,"quality",generationQuality);
            var quote=submission.quote(f.user(),f.plan(),199L,299L,mode);
            var task=submission.confirm(f.user(),f.plan(),new ConfirmRequest("review-boundary-"+mode,199L,299L,quote.totalMicro(),mode,null,cap,null));
            assertEquals(1,adapter.videos);
            var requests=org.mockito.ArgumentCaptor.forClass(com.vimix.agent.service.AgentUnitService.StartRequest.class);
            verify(sdk).start(requests.capture()); assertTrue(requests.getValue().text().contains("首镜没有上一段"));
            var checks=com.vimix.workbench.service.VideoQualityReport.REQUIRED.stream().sorted()
                    .map(name->new com.vimix.workbench.service.VideoQualityReport.Check(name,"PASS","本机模拟验收" )).toList();
            var result=new com.vimix.agent.model.AgentModels.UnitResult("boundary","completed",json.writeValueAsString(new com.vimix.workbench.service.VideoQualityReport("PASS","本机测试通过",checks)),null,"fixture-run",true);
            var first=generationQuality.byTask(task.id()).getFirst();
            var firstUnit=mock(com.vimix.workbench.model.WorkbenchRows.AgentUnitRow.class); when(firstUnit.taskId()).thenReturn(first.reviewTaskId());
            billing.releaseUnused(first.authorizationId()); gate.complete(firstUnit,tasks.find(first.reviewTaskId()).orElseThrow(),result); gate.afterComplete(firstUnit,result);
            assertEquals(2,adapter.videos);
            verify(sdk,times(2)).start(requests.capture());
            var second=requests.getValue();
            assertTrue(second.text().contains("实际执行："+(mode.equals("AUTO") ? "REBUILD" : "CONTINUE")));
            assertTrue(java.util.regex.Pattern.compile("\"transition\"\\s*:\\s*\"CONTINUE\"").matcher(second.text()).find(),"保留方案预设，但实际AUTO重建时必须按REBUILD验收");
            var boundary=second.images().stream().filter(image->image.name().startsWith("上一镜")).toList();
            assertEquals(3,boundary.size()); assertTrue(second.images().getFirst().name().startsWith("上一镜"));
            assertTrue(boundary.getFirst().name().contains("0.600秒")); assertTrue(boundary.getLast().name().contains("0.960秒"));
            for (var image:boundary) {
                var frame=ImageIO.read(new java.io.ByteArrayInputStream(java.util.Base64.getDecoder().decode(image.base64())));
                var color=new Color(frame.getRGB(frame.getWidth()/2,frame.getHeight()/2));
                assertTrue(color.getRed()>180 && color.getGreen()<70,"上一镜真实红色视频的结尾，不是下一镜或输入图");
            }
            var finalReview=generationQuality.byTask(task.id()).getLast();
            var finalUnit=mock(com.vimix.workbench.model.WorkbenchRows.AgentUnitRow.class); when(finalUnit.taskId()).thenReturn(finalReview.reviewTaskId());
            billing.releaseUnused(finalReview.authorizationId()); gate.complete(finalUnit,tasks.find(finalReview.reviewTaskId()).orElseThrow(),result); gate.afterComplete(finalUnit,result);
            assertEquals("SUCCEEDED",tasks.find(task.id()).orElseThrow().status());
            assertEquals(0,credits.account(f.user()).orElseThrow().reservedMicro());
            actualRunner.resume(task.id()); assertEquals(2,adapter.videos);
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(planner,"qualityPolicy",null); }
    }

    @org.junit.jupiter.api.Test
    void realDeliveredClipWaitsForContentReviewAndUncertaintyStopsTheNextSupplierRequest() throws Exception {
        Fixture f=project("16:9");
        var tx=new TransactionTemplate(manager);
        var policy=mock(com.vimix.workbench.service.GenerationQualityPolicy.class);
        var cap=new GenerationPlanner.ReviewQuote(99,"本机验收测试",99,1000,2,2000,"high","fixture-fingerprint",false);
        when(policy.quote(eq(f.user()),eq(f.plan()),eq(2),anyList())).thenReturn(cap);
        org.springframework.test.util.ReflectionTestUtils.setField(planner,"qualityPolicy",policy);
        try {
            var adapter=new LocalSamples();
            var completion=new MediaTaskCompletionService(tasks,projects,billing,inputs,mock(AdminAuthService.class),tx,clock,new MediaRecoveryProperties(5,5));
            org.springframework.test.util.ReflectionTestUtils.setField(completion,"quality",generationQuality);
            var actualRunner=new GenerationRunner(tasks,projects,plans,generationInputs,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,clock,completion,new VideoFramePreparation(properties));
            var asr=mock(com.vimix.analysis.service.TranscriptService.class);
            when(asr.transcribe(anyLong(),anyLong(),any(),anyBoolean(),any(),isNull())).thenReturn(new com.vimix.analysis.service.TranscriptService.Transcript(
                    true,"zh",List.of(new com.vimix.analysis.model.AnalysisModels.TranscriptSegment(0.0,.8,"第一镜字幕","本机模拟转写")),"测试"));
            var sdk=mock(com.vimix.agent.service.AgentUnitService.class);
            var gate=new com.vimix.workbench.service.GenerationQualityService(generationQuality,generationInputs,tasks,storage,asr,
                    new com.vimix.workbench.service.VideoQualityMedia(properties),catalog,billing,taskCreation(),sdk,projects,completion,tx,properties,json,clock);
            org.springframework.test.util.ReflectionTestUtils.setField(gate,"runner",actualRunner);
            org.springframework.test.util.ReflectionTestUtils.setField(gate,"plans",plans);
            org.springframework.test.util.ReflectionTestUtils.setField(actualRunner,"quality",gate);
            var submission=generation(actualRunner);
            org.springframework.test.util.ReflectionTestUtils.setField(submission,"quality",generationQuality);
            var quote=submission.quote(f.user(),f.plan(),199L,299L,"CONTINUOUS");
            assertEquals(9000,quote.totalMicro());
            var task=submission.confirm(f.user(),f.plan(),new ConfirmRequest("content-gated-local-chain",199L,299L,quote.totalMicro(),"CONTINUOUS",null,cap,null));
            assertEquals(1,adapter.videos,"第一段验收完成前不能提交下一段");
            assertEquals("RUNNING",tasks.find(task.id()).orElseThrow().status());
            var states=generationQuality.byTask(task.id()); assertEquals(2,states.size());
            var first=states.getFirst(); assertEquals("RUNNING",first.state()); assertNotNull(first.reviewTaskId());
            verify(sdk,times(1)).start(any());
            assertEquals("QUEUED",tasks.steps(task.id()).getLast().status());
            var report=new com.vimix.workbench.service.VideoQualityReport("NEEDS_REVIEW","采样证据不足",List.of(new com.vimix.workbench.service.VideoQualityReport.Check("ACTION","UNCERTAIN","需要查看动作过程")));
            var unit=mock(com.vimix.workbench.model.WorkbenchRows.AgentUnitRow.class); when(unit.taskId()).thenReturn(first.reviewTaskId());
            var child=tasks.find(first.reviewTaskId()).orElseThrow();
            // SDK在测试边界被替换；没有文字调用，模拟正常完成前释放没有使用的授权。
            billing.releaseUnused(first.authorizationId());
            var result=new com.vimix.agent.model.AgentModels.UnitResult("fixture","completed",json.writeValueAsString(report),null,"fixture-run",true);
            gate.complete(unit,child,result); gate.afterComplete(unit,result);
            assertEquals("PARTIAL",tasks.find(task.id()).orElseThrow().status());
            assertEquals("VIDEO_QUALITY_BLOCKED",tasks.find(task.id()).orElseThrow().errorCode());
            assertEquals("FAILED",tasks.steps(task.id()).getLast().status());
            assertEquals(1,adapter.videos); assertEquals(2,tasks.candidatesByTask(task.id()).size());
            assertEquals("CANCELLED",generationQuality.byTask(task.id()).getLast().state());
            assertEquals(0,credits.account(f.user()).orElseThrow().reservedMicro());
            assertEquals(996000,credits.account(f.user()).orElseThrow().balanceMicro(),"仅已交付的一图一视频计费");
            actualRunner.resume(task.id()); assertEquals(1,adapter.videos,"终态重复调度不得再次提交供应商");
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(planner,"qualityPolicy",null); }
    }

    @BeforeAll
    void services() {
        properties = mock(VimixProperties.class);
        when(properties.dataPath()).thenReturn(root);
        when(properties.ffmpegTool(anyString())).thenAnswer(call -> call.getArgument(0));
        when(properties.candidateTtlHours()).thenReturn(24);
        storage = new StorageService(storageObjects, new MediaProbe(properties), properties, clock);
        media = new CandidateMediaAccess(tasks, storage,
                new WorkService(workRows, null, null, storage, new TransactionTemplate(manager), clock), clock);
        assets = mock(AssetService.class);
        var profiles = mock(ProfileService.class);
        when(assets.byIds(anyLong(), anyList())).thenReturn(List.of());
        when(profiles.imageGroups(anyLong())).thenReturn(Map.of());
        for (Kind kind : List.of(Kind.IMAGE, Kind.VIDEO)) {
            long id = kind == Kind.IMAGE ? 199 : 299;
            long price = kind == Kind.IMAGE ? 1000 : 3000;
            String protocol = kind == Kind.IMAGE ? "openai-image" : "yuanai-video";
            sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,enabled,input_types,created_at,updated_at)"
                    + " VALUES (" + id + ",'automatic-" + id + "','本机自动成片测试','" + kind.name() + "','" + protocol
                    + "','fixture','local-model',1,'text,image',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO model_price_version(id,model_config_id,version_no,unit_price_micro,effective_at,created_at)"
                    + " VALUES (" + id + "," + id + ",1," + price + ",UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            ModelRow model = new ModelRow(id, "automatic-" + id, "本机自动成片测试", kind.name(), protocol,
                    "fixture", null, null, "local-model", true, null, null, null, "text,image", 6,
                    false, null, true, false, false, null, null);
            PriceRow rate = new PriceRow(id, id, 1, null, null, null, null, price, null, Instant.EPOCH, true, Instant.EPOCH);
            when(catalog.resolve(anyLong(), eq(kind), any())).thenReturn(new Resolved(model, rate, "USER"));
            when(catalog.model(id)).thenReturn(model);
            when(catalog.price(id)).thenReturn(rate);
        }
        plans = mock(PlanService.class);
        review = new GenerationReviewService(generationReviews, tasks, plans, media, clock);
        inputs = new GenerationInputService(generationInputs, assets, storage, media, json, clock, new VideoFramePreparation(properties));
        planner = new GenerationPlanner(catalog, assets, new CreditAccountService(credits, clock), profiles, review);
        queuedRunner = mock(GenerationRunner.class);
        generation = generation(queuedRunner);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void oneConfirmationFreezesBothBudgetsAndExactDependenciesAndRetryReusesTheTask(String mode) {
        Fixture f = project();
        var quote = generation.quote(f.user(), f.plan(), 199L, 299L, mode);
        int imageCount = mode.equals("AUTO") ? 2 : 1;
        assertEquals(imageCount * 1000 + 6000, quote.totalMicro());
        var request = new ConfirmRequest("one-confirmation", 199L, 299L, quote.totalMicro(), mode, null);
        var task = generation.confirm(f.user(), f.plan(), request);
        var steps = tasks.steps(task.id());
        assertEquals(imageCount + 2, steps.size());
        var imageAuth = billing.authorization(tasks.taskAuthorization(task.id(), "IMAGE").orElseThrow());
        var videoAuth = billing.authorization(tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow());
        assertEquals(imageCount, imageAuth.mediaUnits());
        assertEquals(imageCount * 1000, imageAuth.maxMicro());
        assertEquals(2, videoAuth.mediaUnits());
        assertEquals(6000, videoAuth.maxMicro());
        assertEquals(quote.totalMicro(), credits.account(f.user()).orElseThrow().reservedMicro());
        var run = automaticVideos.find(task.id()).orElseThrow();
        assertEquals(mode, run.mode());
        assertEquals(f.plan(), run.planVersionId());
        assertEquals("WAITING", run.state());
        assertNull(run.composeTaskId());
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            var frozen = generationInputs.find(step.id()).orElseThrow();
            assertTrue(frozen.prompt().contains("第" + frozen.shotNo() + "镜"),"冻结执行提示需保留本镜内容并补充实际台词/首帧边界");
            assertEquals(step.stepType().equals("IMAGE") ? 199 : 299, frozen.modelId());
            assertEquals(step.stepType().equals("IMAGE") ? "IMAGES" : "VIDEOS", frozen.stage());
            assertNull(frozen.inputObjectId(), "确认时只冻结依赖，不能偷用历史候选");
            if (step.stepType().equals("IMAGE")) {
                assertNull(frozen.sourceStepId());
                assertEquals("DIRECT", frozen.inputMode());
            } else {
                assertEquals(steps.get(i - 1).id(), frozen.sourceStepId());
                assertEquals(mode.equals("AUTO") || i == 1 ? "GENERATED_IMAGE" : "PREVIOUS_VIDEO_LAST_FRAME", frozen.inputMode());
            }
        }
        assertEquals(task.id(), generation.confirm(f.user(), f.plan(), request).id());
        verify(queuedRunner).start(task.id());
        assertEquals(1, scalar("SELECT COUNT(*) FROM business_task WHERE project_id=" + f.plan() + " AND task_type='GENERATE'"));
        assertEquals(2, scalar("SELECT COUNT(*) FROM task_authorization WHERE task_id=" + task.id()));
        assertEquals(quote.totalMicro(), credits.account(f.user()).orElseThrow().reservedMicro());
        BusinessException duplicate = assertThrows(BusinessException.class, () -> generation.confirm(f.user(), f.plan(),
                new ConfirmRequest("another-key", 199L, 299L, quote.totalMicro(), mode, null)));
        assertEquals(ErrorCode.TASK_ALREADY_SUBMITTED, duplicate.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void insufficientSecondBudgetReleasesTheFirstAndCreatesNoPartialChain(String mode) {
        Fixture f = project();
        sql("UPDATE credit_account SET balance_micro=2500 WHERE user_id=" + f.user());
        sql("UPDATE credit_batch SET total_micro=2500 WHERE user_id=" + f.user());
        var quote = generation.quote(f.user(), f.plan(), 199L, 299L, mode);
        BusinessException error = assertThrows(BusinessException.class, () -> generation.confirm(f.user(), f.plan(),
                new ConfirmRequest("cannot-fund-whole-chain", 199L, 299L, quote.totalMicro(), mode, null)));
        assertEquals(ErrorCode.CREDIT_INSUFFICIENT, error.code());
        assertEquals(0, credits.account(f.user()).orElseThrow().reservedMicro());
        assertEquals(2500, credits.account(f.user()).orElseThrow().balanceMicro());
        assertEquals(0, scalar("SELECT COUNT(*) FROM business_task WHERE project_id=" + f.plan() + " AND task_type='GENERATE'"));
        assertTrue(automaticVideos.forPlan(f.plan()).isEmpty());
        assertEquals("DRAFT", detail(f).plan().status());
        assertEquals(0, scalar("SELECT COUNT(*) FROM billing_authorization WHERE user_id=" + f.user()
                + " AND purpose='GENERATION' AND status='RESERVED'"));
    }

    @ParameterizedTest
    @CsvSource({"AUTO,9:16","CONTINUOUS,9:16","AUTO,16:9","CONTINUOUS,16:9"})
    void realLocalChainAutomaticallyComposesConfirmedAspectRatioAndChargesEachDeliveredUnitOnce(String mode,String aspectRatio) throws Exception {
        Fixture f = project(aspectRatio);
        int width="16:9".equals(aspectRatio) ? 1280 : 720,height="16:9".equals(aspectRatio) ? 720 : 1280;
        LocalSamples adapter = new LocalSamples();
        String laterAspect="16:9".equals(aspectRatio) ? "9:16" : "16:9";
        adapter.afterFirstImage=() -> createLaterDraft(f,laterAspect);
        var completion = new MediaTaskCompletionService(tasks, projects, billing, inputs, mock(AdminAuthService.class),
                new TransactionTemplate(manager), clock, new MediaRecoveryProperties(5, 5));
        var runner = new GenerationRunner(tasks, projects, plans, generationInputs, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, clock, completion, new VideoFramePreparation(properties));
        var actualGeneration = generation(runner);
        var quote = actualGeneration.quote(f.user(), f.plan(), 199L, 299L, mode);
        var request = new ConfirmRequest("complete-local-chain", 199L, 299L, quote.totalMicro(), mode, null);
        var task = actualGeneration.confirm(f.user(), f.plan(), request);
        assertTrue(tasks.steps(task.id()).stream().allMatch(step -> aspectRatio.equals(generationInputs.find(step.id()).orElseThrow().aspectRatio())));
        assertEquals(1,scalar("SELECT COUNT(*) FROM plan_version WHERE project_id="+f.plan()+" AND version_no=2 AND aspect_ratio='"+laterAspect+"'"));
        assertEquals("SUCCEEDED", tasks.find(task.id()).orElseThrow().status(), tasks.steps(task.id()).toString());
        assertEquals("WAITING", automaticVideos.find(task.id()).orElseThrow().state());
        assertTrue(projects.hasUnfinishedWork(f.user(), f.plan()), "自动成片衔接期间仍阻止删除原聊天");
        assertTaskProjection(f, task.id(), "RUNNING");
        assertEquals(0, userTasks.count(f.user(), "SUCCEEDED", "GENERATE"));
        assertEquals(0, userTasks.deleteRemovableEntry(f.user(), task.id()), "生成交付但尚未合成时不能删除自动任务");
        assertEquals(mode.equals("AUTO") ? 2 : 1, adapter.images);
        assertEquals(2, adapter.videos);
        assertEquals(2, adapter.videoInputs.size());
        assertTrue(adapter.videoInputs.stream().allMatch(input -> input.width()==width && input.height()==height));
        assertTrue(adapter.requestRatios.stream().allMatch(aspectRatio::equals),"首帧与视频供应商请求均须使用确认画幅");
        for (var candidate : tasks.candidatesByTask(task.id())) {
            var object = storage.object(candidate.objectId());
            assertEquals(width,object.width());
            assertEquals(height,object.height());
        }
        Color first = adapter.videoInputs.getFirst().center();
        assertTrue(first.getBlue() > 220 && first.getRed() < 30, "首段使用蓝色生成图");
        Color second = adapter.videoInputs.getLast().center();
        if (mode.equals("CONTINUOUS")) {
            assertTrue(second.getRed() > 220 && second.getBlue() < 30 && second.getGreen() < 30,
                    "续段输入必须来自第一段红色视频末帧，不能复用最初蓝色图片：" + second);
        } else {
            assertTrue(second.getRed() > 220 && second.getGreen() > 220 && second.getBlue() < 30,
                    "普通自动成片第二镜应使用本镜黄色生成图：" + second);
        }
        var candidates = new CandidateService(tasks, projects, null, plans, null, null, null, storage,
                properties, clock, media, generationReviews, mock(com.vimix.workbench.mapper.CandidateUsageMapper.class));
        var canvas = mock(ElementCanvasService.class);
        when(canvas.effectiveBindings(f.user(), f.plan())).thenReturn(List.of());
        var audio = mock(AudioTimelineService.class);
        List<Runnable> composeJobs = new ArrayList<>();
        var compose = new ComposeService(plans, candidates, tasks, projects, storage, properties, composeJobs::add,
                json, clock, canvas, assets, taskCreation(), audio, new TransactionTemplate(manager));
        var automatic = new AutomaticVideoService(automaticVideos, tasks, compose, projects, clock);
        automatic.tick();
        assertEquals("COMPOSING", automaticVideos.find(task.id()).orElseThrow().state());
        assertTaskProjection(f, task.id(), "RUNNING");
        assertEquals(0, userTasks.count(f.user(), "SUCCEEDED", "GENERATE"));
        assertEquals(0, userTasks.deleteRemovableEntry(f.user(), task.id()), "合成进行中仍不能删除自动任务");
        assertEquals(1, composeJobs.size());
        composeJobs.getFirst().run();
        automatic.tick();
        var run = automaticVideos.find(task.id()).orElseThrow();
        assertEquals("SUCCEEDED", run.state(), String.valueOf(run.errorMessage()));
        assertTaskProjection(f, task.id(), "SUCCEEDED");
        assertEquals(0, userTasks.count(f.user(), "RUNNING", "GENERATE"));
        assertNotNull(run.composeTaskId());
        assertEquals("SUCCEEDED", tasks.find(run.composeTaskId()).orElseThrow().status());
        var composedCandidates = tasks.candidatesByTask(run.composeTaskId());
        assertEquals(1, composedCandidates.size());
        Path output = storage.path(storage.object(composedCandidates.getFirst().objectId()));
        assertTrue(Files.isRegularFile(output));
        var metadata = json.readTree(command(List.of("ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height,r_frame_rate:format=duration", "-of", "json", output.toString())));
        assertEquals(width,metadata.path("streams").get(0).path("width").asInt());
        assertEquals(height,metadata.path("streams").get(0).path("height").asInt());
        assertEquals("30/1", metadata.path("streams").get(0).path("r_frame_rate").asString());
        assertEquals(2.5, Double.parseDouble(metadata.path("format").path("duration").asString()), 0.10);
        long balance = credits.account(f.user()).orElseThrow().balanceMicro();
        assertEquals(1_000_000 - quote.totalMicro(), balance);
        assertEquals(0, credits.account(f.user()).orElseThrow().reservedMicro());
        for (String kind : List.of("IMAGE", "VIDEO")) {
            var auth = billing.authorization(tasks.taskAuthorization(task.id(), kind).orElseThrow());
            assertEquals("SETTLED", auth.status());
            assertEquals(auth.maxMicro(), auth.settledMediaMicro());
        }
        assertEquals(task.id(), actualGeneration.confirm(f.user(), f.plan(), request).id());
        runner.start(task.id());
        automatic.tick();
        assertEquals(run.composeTaskId(), compose.composeAutomatic(f.user(), f.plan(), f.plan(), task.id()).id());
        assertEquals(mode.equals("AUTO") ? 2 : 1, adapter.images);
        assertEquals(2, adapter.videos);
        assertEquals(balance, credits.account(f.user()).orElseThrow().balanceMicro());
        assertEquals(1, scalar("SELECT COUNT(*) FROM business_task WHERE project_id=" + f.plan() + " AND task_type='COMPOSE'"));
        assertEquals(1, tasks.candidatesByTask(run.composeTaskId()).size());
        assertTrue(tasks.candidatesByTask(task.id()).stream().noneMatch(candidate -> candidate.selectedForCompose()),
                "自动成片无需用户逐段选入合成，也不改写手工选用状态");
        assertEquals(1, userTasks.deleteRemovableEntry(f.user(), task.id()), "成片完成后允许移除用户任务条目");
        assertTrue(userTasks.findOwned(f.user(), task.id()).isEmpty());
        assertEquals(0, userTasks.count(f.user(), "SUCCEEDED", "GENERATE"));
        assertEquals("SUCCEEDED", tasks.find(task.id()).orElseThrow().status(), "移除列表条目保留执行和计费记录");
        assertEquals(balance, credits.account(f.user()).orElseThrow().balanceMicro());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void completedGenerationWithFailedCompositionIsListedAsPartialAndCanBeRemoved(String mode) {
        Fixture f = project();
        var quote = generation.quote(f.user(), f.plan(), 199L, 299L, mode);
        var task = generation.confirm(f.user(), f.plan(),
                new ConfirmRequest("failed-composition-projection", 199L, 299L, quote.totalMicro(), mode, null));
        tasks.updateStatus(task.id(), "SUCCEEDED", null, null, clock.instant());
        automaticVideos.finish(task.id(), "FAILED", "片段已交付，合成失败", clock.instant());
        assertTaskProjection(f, task.id(), "PARTIAL");
        assertEquals(0, userTasks.count(f.user(), "SUCCEEDED", "GENERATE"));
        assertEquals(0, userTasks.count(f.user(), "RUNNING", "GENERATE"));
        assertEquals(1, userTasks.deleteRemovableEntry(f.user(), task.id()));
        assertTrue(userTasks.findOwned(f.user(), task.id()).isEmpty());
        assertEquals("SUCCEEDED", tasks.find(task.id()).orElseThrow().status());
    }

    private void assertTaskProjection(Fixture f, long taskId, String status) {
        assertEquals(status, userTasks.findOwned(f.user(), taskId).orElseThrow().status());
        var all = userTasks.list(f.user(), null, "GENERATE", 20, 0);
        assertEquals(List.of(taskId), all.stream().map(row -> row.id()).toList());
        assertEquals(status, all.getFirst().status());
        var query = new TaskListQuery(status, "GENERATE", "自动成片验收", null, null, null);
        assertEquals(1, userTasks.countFiltered(f.user(), query));
        var filtered = userTasks.listFiltered(f.user(), query, 20, 0);
        assertEquals(List.of(taskId), filtered.stream().map(row -> row.id()).toList());
        assertEquals(status, filtered.getFirst().status());
    }

    private GenerationService generation(GenerationRunner runner) {
        return new GenerationService(plans, planner, billing, tasks, projects, runner, new TransactionTemplate(manager),
                json, clock, taskCreation(), review, generationReviews, generationInputs, inputs, automaticVideos);
    }

    private void configureSpeechFixture() {
        if (scalar("SELECT COUNT(*) FROM model_config WHERE id=399")==0) {
            sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,enabled,input_types,created_at,updated_at) VALUES (399,'speech-fixture','本机配音替身','SPEECH','openai-speech','fixture','speech',1,'text',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO model_price_version(id,model_config_id,version_no,unit_price_micro,effective_at,created_at) VALUES (399,399,1,1000,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        }
        var model=new ModelRow(399,"speech-fixture","配音替身","SPEECH","openai-speech","fixture",null,null,"speech",false,null,null,null,"text",null,false,null,true,false,false,null,null);
        var price=new PriceRow(399,399,1,null,null,null,null,1000L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(anyLong(),eq(Kind.SPEECH),any())).thenReturn(new Resolved(model,price,"USER")); when(catalog.model(399)).thenReturn(model); when(catalog.price(399)).thenReturn(price);
    }

    private record Fixture(long user,long plan,String aspectRatio) { }

    private Fixture project() {
        return project("9:16");
    }

    private Fixture project(String aspectRatio) {
        long user = unit(0).userId(), plan = user * 1000;
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + plan + "," + user
                + ",'SAME_STYLE','自动成片验收','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO plan_version(id,project_id,version_no,status,title,script_text,author,created_at,aspect_ratio) VALUES ("
                + plan + "," + plan + ",1,'DRAFT','方案','文案','USER',UTC_TIMESTAMP(3),'"+aspectRatio+"')");
        for (int i = 1; i <= 2; i++) {
            sql("INSERT INTO plan_shot(id,plan_version_id,shot_no,duration_ms,visual,generation_method,prompt) VALUES ("
                    + (plan + i) + "," + plan + "," + i + "," + (i == 1 ? 1000 : 1500)
                    + ",'画面','TEXT_TO_VIDEO','第" + i + "镜')");
        }
        Fixture fixture = new Fixture(user,plan,aspectRatio);
        when(plans.detail(user, plan)).thenAnswer(call -> detail(fixture));
        when(plans.confirm(user, plan)).thenAnswer(call -> {
            sql("UPDATE plan_version SET status='CONFIRMED',confirmed_at=UTC_TIMESTAMP(3) WHERE id=" + plan);
            return detail(fixture).plan();
        });
        return fixture;
    }

    private PlanDetail detail(Fixture f) {
        boolean confirmed = scalar("SELECT COUNT(*) FROM plan_version WHERE id=" + f.plan() + " AND status='CONFIRMED'") == 1;
        var plan = new PlanRow(f.plan(), f.plan(), 1, confirmed ? "CONFIRMED" : "DRAFT", "方案", null, "文案",
                null,null,null,null,"USER",false,Instant.EPOCH,confirmed ? Instant.EPOCH : null,"VIDEO",f.aspectRatio());
        var first = new ShotRow(f.plan() + 1, f.plan(), 1, 1000, "画面", "第一镜字幕", null, null, "TEXT_TO_VIDEO", "第1镜", null, false);
        var second = new ShotRow(f.plan() + 2, f.plan(), 2, 1500, "画面", "第二镜字幕", null, null, "TEXT_TO_VIDEO", "第2镜", null, false);
        return new PlanDetail(plan, List.of(first, second), Map.of());
    }

    private void createLaterDraft(Fixture f,String aspectRatio) {
        long id=f.plan()+500;
        sql("INSERT INTO plan_version(id,project_id,version_no,status,title,script_text,author,created_at,aspect_ratio) VALUES ("
                +id+","+f.plan()+",2,'DRAFT','后来修改的方案','新文案','USER',UTC_TIMESTAMP(3),'"+aspectRatio+"')");
        var draft=new PlanRow(id,f.plan(),2,"DRAFT","后来修改的方案",null,"新文案",null,null,null,null,"USER",false,
                clock.instant(),null,"VIDEO",aspectRatio);
        when(plans.versions(f.user(),f.plan())).thenReturn(List.of(draft,detail(f).plan()));
        when(plans.detail(f.user(),id)).thenReturn(new PlanDetail(draft,List.of(),Map.of()));
    }

    private record FrameEvidence(int width, int height, Color center) { }

    private static final class LocalSamples implements MediaAdapter {
        int images;
        int videos;
        int speeches;
        double speechSeconds=.6;
        final List<FrameEvidence> videoInputs = new ArrayList<>();
        final List<String> requestRatios = new ArrayList<>();
        Runnable afterFirstImage=() -> { };

        @Override public boolean supports(ModelRow model) { return model.id() == 199 || model.id() == 299 || model.id()==399; }

        @Override public Submission submit(Input input) {
            requestRatios.add(input.aspectRatio());
            try {
                if (input.kind()==MediaAdapter.Kind.SPEECH) {
                    speeches++; Path output=input.workDir().resolve("local-speech-"+speeches+".mp3");
                    command(List.of("ffmpeg","-v","error","-y","-f","lavfi","-i","sine=frequency=880:duration="+speechSeconds,"-c:a","libmp3lame",output.toString()));
                    return new Submission("local-speech-"+speeches,output);
                }
                if (input.kind() == MediaAdapter.Kind.IMAGE) {
                    images++;
                    if (images==1) afterFirstImage.run();
                    BufferedImage image = new BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB);
                    var graphics = image.createGraphics();
                    try { graphics.setColor(images == 1 ? Color.BLUE : Color.YELLOW); graphics.fillRect(0, 0, 160, 90); }
                    finally { graphics.dispose(); }
                    Path output = input.workDir().resolve("local-image-" + images + ".png");
                    ImageIO.write(image, "png", output.toFile());
                    return new Submission("local-image-" + images, output);
                }
                videos++;
                assertNotNull(input.inputImage(), "视频必须拿到依赖生成的真实首帧文件");
                assertNull(input.inputVideo());
                BufferedImage frame = ImageIO.read(input.inputImage().toFile());
                assertNotNull(frame);
                videoInputs.add(new FrameEvidence(frame.getWidth(), frame.getHeight(),
                        new Color(frame.getRGB(frame.getWidth() / 2, frame.getHeight() / 2))));
                Path output = input.workDir().resolve("local-video-" + videos + ".mp4");
                command(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                        "color=c=" + (videos == 1 ? "red" : "lime") + ":s=160x90:r=24", "-t",
                        String.format(Locale.ROOT, "%.3f", input.durationMs() / 1000.0), "-c:v", "libx264", "-preset", "ultrafast",
                        "-pix_fmt", "yuv420p", output.toString()));
                return new Submission("local-video-" + videos, output);
            } catch (IOException ex) { throw new IllegalStateException(ex); }
        }

        @Override public Poll poll(Input input, String taskId) { throw new AssertionError("本机同步样片无需轮询"); }
    }

    private static String command(List<String> args) throws IOException {
        Path log = Files.createTempFile(root, "automatic-media-", ".log");
        Process process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "本机媒体命令超时：" + args.getFirst());
            String output = Files.readString(log);
            assertEquals(0, process.exitValue(), output);
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }
}
