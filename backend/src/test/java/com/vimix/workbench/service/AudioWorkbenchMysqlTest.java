package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.*;
import com.vimix.audio.mapper.AudioMapper;
import com.vimix.audio.model.AudioModels.*;
import com.vimix.audio.service.*;
import com.vimix.common.config.*;
import com.vimix.common.web.*;
import com.vimix.credit.mapper.*;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.mapper.MediaRecoveryMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;

/** 独立随机MySQL库＋本机HTTP＋真实MP3解码；不使用外部模型或业务数据。 */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AudioWorkbenchMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir static Path files;
    private AudioMapper audio;
    private StorageService storage;
    private AudioTimelineService timeline;
    private AudioAnalysisService analysis;
    private SpeechService speech;
    private BillingService billing;
    private MediaTaskCompletionService completion;
    private TranscriptService transcripts;
    private HttpServer server;
    private byte[] mp3;
    private int responseCode=200;
    private final AtomicInteger calls=new AtomicInteger();
    private long modelId;
    private AssetService assets;
    private MediaRecoveryMapper recovery;
    private ModelCatalogService catalog;
    private SecretResolver secrets;
    private VimixProperties properties;
    private ModelConnectionMapper connectionRows;

    @BeforeAll void audioFixture() throws Exception {
        var source=jdbc.getDataSource();
        try (Connection c=source.getConnection()) {
            var runner=new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            for (String name:List.of("004_comment_avatar.sql","011_model_connections.sql","012_sdk_billing.sql",
                    "013_model_catalog_deletion.sql","014_audio_transcription.sql","018_user_model_defaults.sql")) {
                try (Reader in=Files.newBufferedReader(Path.of("..","database","upgrade",name))) { runner.runScript(in); }
            }
        }
        var config=new Configuration(new Environment("audio-private",new SpringManagedTransactionFactory(),source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        for (Class<?> type:List.of(AudioMapper.class,StorageMapper.class,AssetMapper.class,BillingMapper.class,CreditMapper.class,
                SdkBillingMapper.class,ModelMapper.class,ModelConnectionMapper.class,MediaRecoveryMapper.class)) config.addMapper(type);
        var session=new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        audio=session.getMapper(AudioMapper.class); recovery=session.getMapper(MediaRecoveryMapper.class);
        properties=mock(VimixProperties.class); when(properties.dataPath()).thenReturn(files); when(properties.isLocal()).thenReturn(true);
        when(properties.ffmpegTool(anyString())).thenAnswer(inv -> inv.getArgument(0)); when(properties.candidateTtlHours()).thenReturn(24);
        when(properties.publicBaseUrl()).thenReturn("http://127.0.0.1"); when(properties.credentialKey()).thenReturn("fixture-signing-key");
        storage=new StorageService(session.getMapper(StorageMapper.class),new MediaProbe(properties),properties,clock);
        assets=new AssetService(session.getMapper(AssetMapper.class),storage,mock(CapacityService.class),transaction(),clock);
        var access=new CandidateMediaAccess(tasks,storage,mock(WorkService.class),clock);
        var sources=new AudioSourceService(assets,tasks,access,storage); transcripts=mock(TranscriptService.class);
        timeline=proxy(new AudioTimelineService(audio,projectService,projects,sources,storage,transcripts,clock),AudioTimelineService.class);
        analysis=new AudioAnalysisService(sources,projectService,planService,storage,transcripts,properties);
        catalog=proxy(new ModelCatalogService(session.getMapper(ModelMapper.class),properties,clock),ModelCatalogService.class);
        connectionRows=session.getMapper(ModelConnectionMapper.class);
        billing=proxy(new BillingService(session.getMapper(CreditMapper.class),session.getMapper(BillingMapper.class),catalog,
                session.getMapper(SdkBillingMapper.class),clock),BillingService.class);
        completion=new MediaTaskCompletionService(tasks,projects,billing,mock(GenerationInputService.class),mock(AdminAuthService.class),
                transaction(),clock,new MediaRecoveryProperties(5,5));
        Path sample=files.resolve("sample.mp3");
        Process ffmpeg=new ProcessBuilder("ffmpeg","-v","error","-y","-f","lavfi","-i","sine=frequency=600:duration=2",
                "-c:a","libmp3lame",sample.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        assertEquals(0,ffmpeg.waitFor()); mp3=Files.readAllBytes(sample);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/audio/speech",exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            byte[] result=responseCode==200 ? mp3 : "{\"error\":\"fixture unavailable\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",responseCode==200 ? "audio/mpeg" : "application/json");
            exchange.sendResponseHeaders(responseCode,result.length); exchange.getResponseBody().write(result); exchange.close();
        }); server.start();
        secrets=mock(SecretResolver.class);
        when(secrets.forModel(any())).thenReturn(new SecretResolver.ModelCredentials("http://127.0.0.1:"+server.getAddress().getPort()+"/v1","fixture"));
        speech=speech(tasks,completion,interruptions(completion),Runnable::run);
        jdbc.update("INSERT INTO model_config(code,display_name,kind,protocol,provider,model_id,enabled,created_at,updated_at)"
                + " VALUES('audio-fixture','测试配音','SPEECH','openai-speech','fixture','tts-fixture',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        modelId=jdbc.queryForObject("SELECT id FROM model_config WHERE code='audio-fixture'",Long.class);
        jdbc.update("INSERT INTO model_price_version(model_config_id,version_no,unit_price_micro,effective_at,enabled,created_at)"
                + " VALUES(?,1,1500000,UTC_TIMESTAMP(3),1,UTC_TIMESTAMP(3))",modelId);
    }
    @AfterAll void stopAudioFixture() { if (server!=null) server.stop(0); }

    @Test void timelinesValidateOwnershipRevisionAndAtomicReplacement() throws Exception {
        long owner=user(),other=user(); var project=project(owner); long asset=asset(owner);
        var one=timeline.save(owner,project.id(),new SaveTimeline(0,.3,List.of(track("voice","VOICE",asset,null))));
        assertEquals(1,one.revision()); assertEquals(.3,one.originalVolume()); assertNotNull(one.tracks().getFirst().url());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,() -> timeline.get(other,project.id())).code());
        assertThrows(BusinessException.class,() -> timeline.save(owner,project.id(),new SaveTimeline(0,1,List.of())));
        assertEquals(1,timeline.get(owner,project.id()).tracks().size());
        long foreign=asset(other);
        assertThrows(BusinessException.class,() -> timeline.save(owner,project.id(),new SaveTimeline(1,1,List.of(track("bad","MUSIC",foreign,null)))));
        assertEquals(1,timeline.get(owner,project.id()).revision(),"失败替换必须回滚revision与旧音轨");
        assets.delete(owner,asset);
        assertTrue(timeline.get(owner,project.id()).tracks().getFirst().unavailable());
        long replacement=asset(owner);
        assertEquals(2,timeline.save(owner,project.id(),new SaveTimeline(1,1,List.of(track("voice","VOICE",asset,null),
                track("new","SFX",replacement,null)))).tracks().size(),"原样失效项不阻碍编辑其他轨");
        assertEquals(0,timeline.save(owner,project.id(),new SaveTimeline(2,1,List.of())).tracks().size(),"失效项仍可明确删除");
    }

    @Test void localMusicSuggestionsNeverCallSpeechRecognitionAndAssetTracksCanFork() throws Exception {
        long owner=user(); var source=project(owner); var target=project(owner); long asset=asset(owner);
        var suggestion=analysis.analyze(owner,source.id(),new Source(asset,null,"MUSIC"));
        assertTrue(suggestion.durationMs()>1900); assertFalse(suggestion.energy().isEmpty());
        assertTrue(suggestion.note().contains("未调用转写")); verifyNoInteractions(transcripts);
        timeline.save(owner,source.id(),new SaveTimeline(0,.4,List.of(track("bgm","MUSIC",asset,null))));
        transaction().executeWithoutResult(tx -> timeline.copyAssetTracks(source.id(),target.id(),clock.instant()));
        assertEquals(.4,timeline.get(owner,target.id()).originalVolume()); assertEquals(asset,timeline.get(owner,target.id()).tracks().getFirst().assetId());
        var audioRows=audio.nonSpeechAssetIds(source.id()); assertEquals(List.of(asset),audioRows);
        projectService.delete(owner,target.id()); assertTrue(audio.tracks(target.id()).isEmpty()); assertTrue(audio.settings(target.id()).isEmpty());
    }

    @Test void successfulSpeechCreatesAudioCandidateAndSettlesOnlyOnce() {
        responseCode=200; long owner=fundedUser(); var project=project(owner); int before=calls.get();
        var request=new SpeechService.Request(modelId,"这是一段商品口播。","alloy",1);
        var quote=speech.quote(owner,project.id(),request); assertEquals(before,calls.get(),"报价不调用上游");
        var submit=new SpeechService.Submit(modelId,request.text(),request.voice(),request.speed(),quote,key());
        var task=speech.submit(owner,project.id(),submit); assertEquals("SUCCEEDED",task.status());
        var candidate=tasks.candidatesByTask(task.id()).getFirst(); assertEquals("AUDIO",candidate.kind());
        assertEquals("SETTLED",billing.authorization(task.authorizationId()).status());
        assertEquals(8_500_000L,jdbc.queryForObject("SELECT balance_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(task.id(),speech.submit(owner,project.id(),submit).id()); assertEquals(before+1,calls.get());
        var changed=new SpeechService.Submit(modelId,"更换文案",request.voice(),request.speed(),quote,submit.idempotencyKey());
        assertThrows(BusinessException.class,() -> speech.submit(owner,project.id(),changed)); assertEquals(before+1,calls.get());
        var track=track("generated","VOICE",null,candidate.id());
        timeline.save(owner,project.id(),new SaveTimeline(0,0,List.of(track)));
        assertFalse(timeline.get(owner,project.id()).tracks().getFirst().unavailable());
        long duration=storage.object(candidate.objectId()).durationMs();
        var captions=new TrackInput("captions","VOICE",null,candidate.id(),"配音字幕",0,duration,1000,1000+duration,1,false,0,0,false,true);
        timeline.save(owner,project.id(),new SaveTimeline(1,0,List.of(captions)));
        var mix=transaction().execute(tx -> timeline.snapshot(owner,project.id(),task.id()));
        assertTrue(mix.replacePlanSubtitles());
        assertEquals(List.of(new Cue(1000,1000+duration,request.text())),mix.subtitles(),"完整配音不需要额外ASR也有准确整段文本字幕");
        long recording=0;
        try { recording=asset(owner); } catch (Exception ex) { throw new IllegalStateException(ex); }
        var unknownVoice=new TrackInput("recording","VOICE",recording,null,"录音",0,1800,0,1800,1,false,0,0,false,true);
        timeline.save(owner,project.id(),new SaveTimeline(2,0,List.of(unknownVoice)));
        assertThrows(BusinessException.class,() -> transaction().execute(tx -> timeline.snapshot(owner,project.id(),task.id())),
                "无真实转写录音不能悄悄使用旧方案字幕");
        var otherProject=project(owner);
        assertThrows(BusinessException.class,() -> timeline.save(owner,otherProject.id(),new SaveTimeline(0,1,List.of(track))));
    }

    @Test void freeLocalSpeechDeliversWithZeroBalanceAndNoCreditLedgerOrAllocation() {
        responseCode=200; long owner=unfundedUser(),local=freeLocalModel(); var project=project(owner); int before=calls.get();
        var input=new SpeechService.Request(local,"本机免费中文口播。","alloy",1);
        var quote=speech.quote(owner,project.id(),input);
        assertEquals(0,quote.maxMicro()); assertEquals(before,calls.get());
        assertTrue(speech.options(owner,project.id()).models().stream().anyMatch(m -> m.id()==local && m.priceReady()));
        var submit=new SpeechService.Submit(local,input.text(),input.voice(),input.speed(),quote,key());
        var task=speech.submit(owner,project.id(),submit);
        assertEquals("SUCCEEDED",task.status()); assertEquals(1,tasks.candidatesByTask(task.id()).size());
        assertEquals(0,billing.authorization(task.authorizationId()).maxMicro());
        assertEquals(0,billing.authorization(task.authorizationId()).settledMicro());
        assertEquals("RELEASED",billing.authorization(task.authorizationId()).status());
        assertEquals(task.id(),speech.submit(owner,project.id(),submit).id()); assertEquals(before+1,calls.get());
        assertFreeAccountUnchanged(owner);
    }

    @Test void freeLocalSpeechFailureAndUnknownRecoveryNeverWriteCreditMutations() {
        long owner=unfundedUser(),local=freeLocalModel(); var project=project(owner);
        responseCode=422; var failed=submit(owner,project.id(),local);
        assertEquals("FAILED",failed.status()); assertEquals("RELEASED",billing.authorization(failed.authorizationId()).status());
        responseCode=503; var unknown=submit(owner,project.id(),local); int after=calls.get();
        assertEquals("UNKNOWN",unknown.status()); assertEquals("RECONCILING",billing.authorization(unknown.authorizationId()).status());
        long step=tasks.steps(unknown.id()).getFirst().id();
        jdbc.update("UPDATE task_step SET started_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 6 MINUTE) WHERE id=?",step);
        assertTrue(completion.expire(unknown.id(),step));
        assertEquals("FAILED",tasks.find(unknown.id()).orElseThrow().status());
        assertEquals("RELEASED",billing.authorization(unknown.authorizationId()).status());
        assertEquals(after,calls.get()); assertFreeAccountUnchanged(owner);
    }

    @Test void rejectedAndUnknownSpeechReleaseCreditsWithinDeadlineAndLateDeliveryCannotCharge() {
        long owner=fundedUser(); var project=project(owner);
        responseCode=404; var rejected=submit(owner,project.id());
        assertEquals("FAILED",rejected.status()); assertEquals("RELEASED",billing.authorization(rejected.authorizationId()).status());
        responseCode=503; var unknown=submit(owner,project.id());
        assertEquals("UNKNOWN",unknown.status()); assertEquals("RECONCILING",billing.authorization(unknown.authorizationId()).status());
        long step=tasks.steps(unknown.id()).getFirst().id();
        jdbc.update("UPDATE task_step SET started_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 6 MINUTE) WHERE id=?",step);
        assertTrue(recovery.expired(clock.instant().minus(Duration.ofMinutes(5)),clock.instant().minus(Duration.ofMinutes(5)),100).stream().anyMatch(s -> s.id()==step));
        assertTrue(completion.expire(unknown.id(),step)); assertEquals("FAILED",tasks.find(unknown.id()).orElseThrow().status());
        assertEquals("RELEASED",billing.authorization(unknown.authorizationId()).status());
        var now=clock.instant();
        assertFalse(completion.deliver(new CandidateRow(0,owner,project.id(),unknown.id(),step,null,"AUDIO","迟到结果",null,null,
                "AVAILABLE",false,false,now,now.plus(Duration.ofHours(24)))));
        assertEquals(10_000_000L,jdbc.queryForObject("SELECT balance_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(0L,jdbc.queryForObject("SELECT reserved_micro FROM credit_account WHERE user_id=?",Long.class,owner));
    }

    @Test void firstStepReadAndFirstRecoveryFailureAreRetriedWithoutCallingSpeechProvider() {
        long owner=fundedUser(); var project=project(owner); int before=calls.get();
        var unstableTasks=mock(TaskMapper.class,org.mockito.AdditionalAnswers.delegatesTo(tasks));
        var readAttempts=new AtomicInteger();
        when(unstableTasks.steps(anyLong())).thenAnswer(invocation -> {
            if (readAttempts.getAndIncrement()==0) throw new IllegalStateException("fixture transient step read");
            return tasks.steps(invocation.getArgument(0));
        });
        var unstableCompletion=spy(completion);
        doThrow(new IllegalStateException("fixture transient reconciliation")).doCallRealMethod()
                .when(unstableCompletion).interrupted(anyLong());
        var runner=interruptions(unstableCompletion);
        var service=speech(unstableTasks,unstableCompletion,runner,Runnable::run);
        var request=new SpeechService.Request(modelId,"首次读取失败的口播","alloy",1);
        var quote=service.quote(owner,project.id(),request);
        var task=service.submit(owner,project.id(),new SpeechService.Submit(modelId,request.text(),request.voice(),request.speed(),quote,key()));
        assertEquals("QUEUED",tasks.find(task.id()).orElseThrow().status(),"结算暂时失败时保留登记等待watchdog重试");
        assertEquals(1_500_000L,jdbc.queryForObject("SELECT reserved_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(before,calls.get());
        runner.retryInterrupted();
        assertEquals("FAILED",tasks.find(task.id()).orElseThrow().status());
        assertEquals("FAILED",tasks.steps(task.id()).getFirst().status());
        assertEquals("RELEASED",billing.authorization(task.authorizationId()).status());
        assertEquals(0L,jdbc.queryForObject("SELECT reserved_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        runner.retryInterrupted();
        verify(unstableCompletion,times(2)).interrupted(task.id());
        assertEquals(before,calls.get(),"恢复只处理本机状态，不重发语音合成");
    }

    @Test void rejectedSpeechExecutorAlsoRegistersRetryableLocalReconciliation() {
        long owner=fundedUser(); var project=project(owner); int before=calls.get();
        var unstableCompletion=spy(completion);
        doThrow(new IllegalStateException("fixture transient reconciliation")).doCallRealMethod()
                .when(unstableCompletion).interrupted(anyLong());
        var runner=interruptions(unstableCompletion);
        var service=speech(tasks,unstableCompletion,runner,command -> { throw new java.util.concurrent.RejectedExecutionException("fixture full"); });
        var request=new SpeechService.Request(modelId,"未进入队列的口播","alloy",1); var quote=service.quote(owner,project.id(),request);
        var task=service.submit(owner,project.id(),new SpeechService.Submit(modelId,request.text(),request.voice(),request.speed(),quote,key()));
        runner.retryInterrupted();
        assertEquals("FAILED",tasks.find(task.id()).orElseThrow().status());
        assertEquals("RELEASED",billing.authorization(task.authorizationId()).status());
        assertEquals(0L,jdbc.queryForObject("SELECT reserved_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(before,calls.get());
    }

    @Test void administratorWaivedSpeechIsClosedByRecoveryWithoutWaitingForDeadlineOrReposting() {
        long owner=fundedUser(); var project=project(owner); responseCode=503;
        var task=submit(owner,project.id()); int afterSubmission=calls.get();
        assertEquals("UNKNOWN",task.status());
        long stepId=tasks.steps(task.id()).getFirst().id();
        assertEquals("RELEASED",billing.waivePending(task.authorizationId()).status());
        assertTrue(generationInputs.closedUnknownSteps(100).stream().anyMatch(step -> step.id()==stepId));
        assertFalse(completion.expire(task.id(),stepId),"已免除授权不能再走超时扣费处理");
        var runner=interruptions(completion); runner.recoverUnknown();
        assertEquals("CANCELLED",tasks.find(task.id()).orElseThrow().status());
        assertEquals("CANCELLED",tasks.steps(task.id()).getFirst().status());
        assertEquals("RECONCILIATION_CLOSED",tasks.steps(task.id()).getFirst().errorCode());
        assertFalse(generationInputs.closedUnknownSteps(100).stream().anyMatch(step -> step.id()==stepId));
        assertEquals(0L,jdbc.queryForObject("SELECT reserved_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(10_000_000L,jdbc.queryForObject("SELECT balance_micro FROM credit_account WHERE user_id=?",Long.class,owner));
        runner.recoverUnknown(); assertEquals(afterSubmission,calls.get(),"免除后的终态恢复不发送或查询语音供应商");
    }

    private GenerationRunner interruptions(MediaTaskCompletionService service) {
        return new GenerationRunner(tasks,projects,planService,generationInputs,catalog,List.of(),mock(GenerationInputService.class),
                storage,billing,properties,Runnable::run,clock,service);
    }
    private SpeechService speech(TaskMapper taskRows,MediaTaskCompletionService service,GenerationRunner runner,java.util.concurrent.Executor executor) {
        return new SpeechService(projectService,projects,catalog,connectionRows,taskRows,new TaskCreationService(tasks,userTasks,projects,transaction()),
                audio,billing,service,secrets,new OpenAiSpeechClient(json),storage,properties,transaction(),executor,clock,json,runner);
    }

    private com.vimix.workbench.model.WorkbenchRows.TaskRow submit(long user,long project) {
        return submit(user,project,modelId);
    }
    private com.vimix.workbench.model.WorkbenchRows.TaskRow submit(long user,long project,long model) {
        var input=new SpeechService.Request(model,"测试口播","alloy",1); var quote=speech.quote(user,project,input);
        return speech.submit(user,project,new SpeechService.Submit(model,input.text(),input.voice(),input.speed(),quote,key()));
    }
    private long unfundedUser() {
        long owner=user(); jdbc.update("INSERT INTO credit_account(user_id,balance_micro,updated_at) VALUES(?,0,UTC_TIMESTAMP(3))",owner);
        return owner;
    }
    private long freeLocalModel() {
        String code="free-"+key(),name="local-"+key();
        jdbc.update("INSERT INTO model_connection(display_name,base_url,created_at,updated_at) VALUES(?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                name,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
        long connection=jdbc.queryForObject("SELECT id FROM model_connection WHERE display_name=?",Long.class,name);
        jdbc.update("INSERT INTO model_config(code,display_name,kind,protocol,provider,base_url,model_id,enabled,connection_id,created_at,updated_at)"
                + " VALUES(?,'本机免费配音','SPEECH','openai-speech','local','https://stale-mirror.example/v1','tts-fixture',1,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",code,connection);
        long model=jdbc.queryForObject("SELECT id FROM model_config WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO model_price_version(model_config_id,version_no,unit_price_micro,effective_at,enabled,created_at)"
                + " VALUES(?,1,0,UTC_TIMESTAMP(3),1,UTC_TIMESTAMP(3))",model);
        return model;
    }
    private void assertFreeAccountUnchanged(long owner) {
        assertEquals(0L,jdbc.queryForObject("SELECT balance_micro+reserved_micro+version FROM credit_account WHERE user_id=?",Long.class,owner));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM credit_ledger WHERE user_id=?",Integer.class,owner));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reservation_allocation a JOIN billing_authorization b ON b.id=a.authorization_id WHERE b.user_id=?",Integer.class,owner));
    }
    private long fundedUser() {
        long owner=user(); jdbc.update("INSERT INTO credit_account(user_id,balance_micro,updated_at) VALUES(?,10000000,UTC_TIMESTAMP(3))",owner);
        jdbc.update("INSERT INTO credit_batch(user_id,source_type,source_ref,total_micro,credited_at) VALUES(?,'GRANT',?,10000000,UTC_TIMESTAMP(3))",owner,key());
        return owner;
    }
    private long asset(long user) throws Exception {
        var object=storage.commit(user,Scope.PERSISTENT,storage.stage(new java.io.ByteArrayInputStream(mp3),1_000_000));
        jdbc.update("INSERT INTO asset(user_id,asset_type,name,object_id,source,created_at,updated_at) VALUES(?,'AUDIO','测试音乐',?,'UPLOAD',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",user,object.id());
        return jdbc.queryForObject("SELECT MAX(id) FROM asset WHERE user_id=?",Long.class,user);
    }
    private TrackInput track(String id,String kind,Long asset,Long candidate) {
        return new TrackInput(id,kind,asset,candidate,"音轨",0,1800,0,1800,1,false,50,50,false,false);
    }
}
