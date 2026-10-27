package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.AssetService;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.CandidateImageEditService;
import com.vimix.workbench.service.CandidateMediaAccess;
import com.vimix.workbench.service.GenerationInputService;
import com.vimix.workbench.service.GenerationPlanner;
import com.vimix.workbench.service.GenerationReviewService;
import com.vimix.workbench.service.GenerationReviewService.ImageSelection;
import com.vimix.workbench.service.GenerationRunner;
import com.vimix.workbench.service.MediaTaskCompletionService;
import com.vimix.workbench.service.GenerationService;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.controller.CandidateImageController;
import com.vimix.workbench.controller.PlanController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.catalina.startup.Tomcat;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

/** 真实私有 MySQL 与文件：阶段、确认输入、幂等、授权与单图编辑；不调用供应商。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationStageMysqlTest extends SdkBillingMysqlFixture {
    @TempDir static Path root;
    @TempDir static Path serverRoot;
    private final Clock clock = Clock.systemUTC();
    private final JsonMapper json = JsonMapper.builder().build();
    private StorageService storage;
    private AssetService assets;
    private CandidateMediaAccess media;
    private GenerationInputService inputs;
    private GenerationReviewService review;
    private GenerationPlanner planner;
    private GenerationService generation;
    private CandidateImageEditService edits;
    private PlanService plans;
    private GenerationRunner runner;
    private VimixProperties properties;

    @BeforeAll
    void services() {
        properties = mock(VimixProperties.class);
        when(properties.dataPath()).thenReturn(root);
        storage = new StorageService(storageObjects, mock(MediaProbe.class), properties, clock);
        media = new CandidateMediaAccess(tasks, storage, new WorkService(workRows, null, null, storage,
                new TransactionTemplate(manager), clock), clock);
        assets = mock(AssetService.class); var profiles = mock(ProfileService.class);
        var creditsView = mock(CreditAccountService.class);
        when(creditsView.summary(anyLong())).thenReturn(new CreditAccountService.CreditSummary(0, 0, 0, 1_000_000, 0, 0, List.of()));
        when(assets.byIds(anyLong(), anyList())).thenReturn(List.of());
        when(profiles.imageGroups(anyLong())).thenReturn(Map.of());
        for (Kind kind : List.of(Kind.IMAGE, Kind.VIDEO)) {
            long id = kind == Kind.IMAGE ? 199 : 299, price = kind == Kind.IMAGE ? 1000 : 3000;
            String protocol=kind==Kind.VIDEO ? "openai-video" : "local-test";
            sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,enabled,input_types,created_at,updated_at)"
                    + " VALUES (" + id + ",'media-" + id + "','本机测试','" + kind.name()
                    + "','"+protocol+"','test','test-model',1,'text,image',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO model_price_version(id,model_config_id,version_no,unit_price_micro,effective_at,created_at)"
                    + " VALUES (" + id + "," + id + ",1," + price + ",UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            ModelRow model = new ModelRow(id, "media-" + id, "本机测试", kind.name(), protocol, "test", null, null,
                    "test-model", true, null, null, null, "text,image", 60, false, null, true, false, false, null, null);
            PriceRow rate = new PriceRow(id, id, 1, null, null, null, null, price, null, Instant.EPOCH, true, Instant.EPOCH);
            when(catalog.resolve(anyLong(), eq(kind), any())).thenReturn(new Resolved(model, rate, "USER"));
            when(catalog.model(id)).thenReturn(model); when(catalog.price(id)).thenReturn(rate);
        }
        plans = mock(PlanService.class);
        review = new GenerationReviewService(generationReviews, tasks, plans, media, clock);
        inputs = new GenerationInputService(generationInputs, assets, storage, media, json, clock);
        planner = new GenerationPlanner(catalog, assets, creditsView, profiles, review);
        runner = mock(GenerationRunner.class);
        generation = new GenerationService(plans, planner, billing, tasks, projects, runner, new TransactionTemplate(manager),
                json, clock, taskCreation(), review, generationReviews, generationInputs, inputs);
        edits = new CandidateImageEditService(tasks, plans, review, generationInputs, planner, generation);
    }

    @Test void unavailableNarrationStopsBeforeSubmittingThePaidVideoAndReleasesBothAuthorizations() throws Exception {
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,enabled,input_types,created_at,updated_at) VALUES (399,'narration-fixture','配音测试','SPEECH','openai-speech','fixture','speech',1,'text',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO model_price_version(id,model_config_id,version_no,unit_price_micro,effective_at,created_at) VALUES (399,399,1,1000,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        var model=new ModelRow(399,"narration-fixture","配音测试","SPEECH","openai-speech","fixture",null,null,"speech",false,null,null,null,"text",null,false,null,true,false,false,null,null);
        var price=new PriceRow(399,399,1,null,null,null,null,1000L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(anyLong(),eq(Kind.SPEECH),any())).thenReturn(new Resolved(model,price,"USER")); when(catalog.model(399)).thenReturn(model); when(catalog.price(399)).thenReturn(price);
        var f=fixture(true); var base=detail(f); var old=base.shots().getFirst();
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","中景","展示商品","站立","展示",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("旁白","alloy","你好。",0,1000,"SYNTHESIZED","NARRATION")),List.of(),List.of());
        var shot=new ShotRow(old.id(),old.planVersionId(),old.shotNo(),old.durationMs(),old.visual(),"你好。",null,null,old.generationMethod(),old.prompt(),null,false,execution.json());
        when(plans.detail(f.user(),f.plan())).thenReturn(new PlanDetail(base.plan(),List.of(shot),Map.of()));
        review.select(f.user(),f.candidate(),true);
        var quote=generation.quote(f.user(),f.plan(),null,null,"VIDEOS"); assertTrue(quote.blockers().isEmpty());
        var task=generation.confirm(f.user(),f.plan(),new ConfirmRequest("narration-unavailable",null,null,quote.totalMicro(),"VIDEOS",List.of(new ImageSelection(f.shot(),f.candidate())),null,399L));
        var steps=tasks.steps(task.id()); assertEquals(List.of("SPEECH","VIDEO"),steps.stream().map(s->s.stepType()).toList());
        assertEquals("SPEECH",generationInputs.find(steps.getFirst().id()).orElseThrow().stage());
        var adapter=mock(MediaAdapter.class); when(adapter.supports(any())).thenReturn(true);
        when(adapter.submit(any())).thenAnswer(call->{assertEquals(MediaAdapter.Kind.SPEECH,call.<MediaAdapter.Input>getArgument(0).kind()); throw new MediaAdapter.RejectedException("PROVIDER_UNAVAILABLE","本机模拟配音未就绪");});
        var actual=new GenerationRunner(tasks,projects,plans,generationInputs,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,clock,completion());
        actual.start(task.id()); verify(adapter,times(1)).submit(any());
        assertEquals("FAILED",tasks.find(task.id()).orElseThrow().status());
        assertEquals("DEPENDENCY_FAILED",tasks.steps(task.id()).getLast().errorCode());
        assertEquals(0,credits.account(f.user()).orElseThrow().reservedMicro());
        assertEquals(1_000_000,credits.account(f.user()).orElseThrow().balanceMicro());
    }

    @Test
    void directVideoFreezesOwnedFirstFrameAndChargesOnlyVideoWithIdempotentConfirmation() throws Exception {
        var f = fixture(false);
        long assetId = f.object() + 10_000_000;
        var asset = new AssetRow(assetId, f.user(), "IMAGE", "已选首帧", null, f.object(), null, "UPLOAD", null, Instant.EPOCH, Instant.EPOCH);
        var listed = new AssetListRow(assetId, "IMAGE", "已选首帧", null, f.object(), null, "UPLOAD", 1L, "image/png", null, null, null, Instant.EPOCH);
        when(assets.get(f.user(), assetId)).thenReturn(asset);
        when(assets.byIds(eq(f.user()), anyList())).thenReturn(List.of(listed));
        sql("UPDATE plan_version SET aspect_ratio='16:9' WHERE id=" + f.plan());
        sql("UPDATE plan_shot SET generation_method='IMAGE_TO_VIDEO' WHERE id=" + f.shot());
        when(plans.detail(f.user(), f.plan())).thenAnswer(invocation -> {
            boolean confirmed = scalar("SELECT COUNT(*) FROM plan_version WHERE id=" + f.plan() + " AND status='CONFIRMED'") == 1;
            var plan = new PlanRow(f.plan(), f.plan(), 1, confirmed ? "CONFIRMED" : "DRAFT", "方案", null, "文案", null,
                    null, null, null, "USER", false, Instant.EPOCH, confirmed ? Instant.EPOCH : null, "VIDEO", "16:9");
            var shot = new ShotRow(f.shot(), f.plan(), 1, 1000, "起身跳舞", null, null, null,
                    "IMAGE_TO_VIDEO", "起身跳舞", null, false);
            return new PlanDetail(plan, List.of(shot), Map.of(f.shot(), List.of(assetId)));
        });
        var quote = generation.quote(f.user(), f.plan(), null, null, "DIRECT_VIDEO");
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        assertEquals(List.of("VIDEO"), quote.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
        assertEquals(3000, quote.totalMicro()); assertNull(quote.review());
        var request = new ConfirmRequest("direct-video-test", null, null, quote.totalMicro(), "DIRECT_VIDEO", null);
        var task = generation.confirm(f.user(), f.plan(), request);
        var steps = tasks.steps(task.id());
        assertEquals(List.of("VIDEO"), steps.stream().map(step -> step.stepType()).toList());
        var frozen = generationInputs.find(steps.getFirst().id()).orElseThrow();
        assertEquals("VIDEOS", frozen.stage()); assertEquals(299, frozen.modelId());
        assertEquals(f.object(), frozen.inputObjectId()); assertEquals("IMAGE", frozen.inputKind());
        assertEquals("DIRECT", frozen.inputMode()); assertNull(frozen.sourceStepId()); assertEquals("16:9", frozen.aspectRatio());
        assertTrue(frozen.prompt().contains("起身跳舞")); assertEquals("[]", frozen.referenceObjectIds());
        assertTrue(tasks.taskAuthorization(task.id(), "IMAGE").isEmpty());
        assertEquals(3000, authorizations.find(tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow()).orElseThrow().maxMicro());
        assertEquals(0, scalar("SELECT COUNT(*) FROM generation_quality_review WHERE task_id=" + task.id()));
        assertEquals(0, scalar("SELECT COUNT(*) FROM automatic_video_run WHERE task_id=" + task.id()));
        assertEquals(0, scalar("SELECT COUNT(*) FROM business_task WHERE project_id=" + f.plan() + " AND task_type='COMPOSE'"));
        var input = inputs.input(f.user(), frozen, catalog.model(299), MediaAdapter.Kind.VIDEO, root);
        assertEquals(storage.path(storage.object(f.object())), input.inputImage()); assertEquals("16:9", input.aspectRatio());
        assertEquals(task.id(), generation.confirm(f.user(), f.plan(), request).id());
        var duplicate = assertThrows(BusinessException.class, () -> generation.confirm(f.user(), f.plan(),
                new ConfirmRequest("different-key", null, null, quote.totalMicro(), "DIRECT_VIDEO", null)));
        assertEquals(ErrorCode.TASK_ALREADY_SUBMITTED, duplicate.code());
        assertEquals(1, scalar("SELECT COUNT(*) FROM business_task WHERE user_id=" + f.user() + " AND task_type='GENERATE'"));
        assertEquals(1, scalar("SELECT COUNT(*) FROM task_authorization WHERE task_id=" + task.id()));

        var adapter = mock(MediaAdapter.class); when(adapter.supports(any())).thenReturn(true);
        when(adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input supplied = call.getArgument(0);
            assertEquals(MediaAdapter.Kind.VIDEO, supplied.kind());
            assertEquals(storage.path(storage.object(f.object())), supplied.inputImage());
            assertEquals("16:9", supplied.aspectRatio());
            throw new MediaAdapter.UnknownResultException("本机模拟结果未知", "direct-original-task");
        });
        var actual = new GenerationRunner(tasks, projects, plans, generationInputs, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, clock, completion());
        actual.start(task.id()); actual.start(task.id());
        assertEquals("UNKNOWN", tasks.find(task.id()).orElseThrow().status());
        assertEquals("direct-original-task", tasks.steps(task.id()).getFirst().providerTaskId());
        assertEquals("RECONCILING", billing.authorization(tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow()).status());
        verify(adapter, times(1)).submit(any()); verify(adapter, never()).poll(any(), any());
    }

    @Test
    void omittedStageConfirmsOnlyImagesAndPersistsNoVideoAuthorization() throws Exception {
        var f = fixture(false); var quote = generation.quote(f.user(), f.plan(), null, null);
        assertEquals("IMAGES", quote.stage());
        var task = generation.confirm(f.user(), f.plan(), new ConfirmRequest("images", null, null, quote.totalMicro(), null, null));
        assertEquals(List.of("IMAGE"), tasks.steps(task.id()).stream().map(s -> s.stepType()).toList());
        assertTrue(tasks.taskAuthorization(task.id(), "VIDEO").isEmpty());
        var input = generationInputs.find(tasks.steps(task.id()).get(0).id()).orElseThrow();
        assertEquals("IMAGES", input.stage()); assertEquals(199, input.modelId()); assertEquals(quote.units().getFirst().prompt(), input.prompt());
        assertTrue(input.prompt().contains("原始画面"));
        assertEquals(1000, authorizations.find(tasks.taskAuthorization(task.id(), "IMAGE").orElseThrow()).orElseThrow().maxMicro());
        assertEquals(task.id(), generation.confirm(f.user(), f.plan(), new ConfirmRequest("images", null, null,
                quote.totalMicro(), null, null)).id());
        assertEquals(1, scalar("SELECT COUNT(*) FROM business_task WHERE user_id=" + f.user() + " AND task_type='GENERATE'"));
    }

    @Test
    void videoCannotUseMissingMappingEvenWhenASelectedImageExists() throws Exception {
        var f = fixture(true); review.select(f.user(), f.candidate(), true);
        var quote = generation.quote(f.user(), f.plan(), null, null, "VIDEOS");
        assertTrue(quote.blockers().isEmpty()); assertEquals(f.candidate(), quote.units().get(0).inputCandidateId());
        long count = scalar("SELECT COUNT(*) FROM billing_authorization WHERE user_id=" + f.user());
        var ex = assertThrows(BusinessException.class, () -> generation.confirm(f.user(), f.plan(),
                new ConfirmRequest("missing", null, null, quote.totalMicro(), "VIDEOS", null)));
        assertEquals(ErrorCode.BAD_REQUEST, ex.code());
        assertEquals(count, scalar("SELECT COUNT(*) FROM billing_authorization WHERE user_id=" + f.user()));
    }

    @Test
    void confirmedVideoFreezesCandidateAndInputsInsteadOfRequotingLater() throws Exception {
        var f = fixture(true); review.select(f.user(), f.candidate(), true);
        var quote = generation.quote(f.user(), f.plan(), null, null, "VIDEOS");
        var task = generation.confirm(f.user(), f.plan(), new ConfirmRequest("videos", null, null, quote.totalMicro(),
                "VIDEOS", List.of(new ImageSelection(f.shot(), f.candidate()))));
        var step = tasks.steps(task.id()).get(0); var frozen = generationInputs.find(step.id()).orElseThrow();
        assertEquals("VIDEO", step.stepType()); assertTrue(tasks.taskAuthorization(task.id(), "IMAGE").isEmpty());
        assertEquals("VIDEOS", frozen.stage()); assertEquals(f.candidate(), frozen.sourceCandidateId());
        assertEquals(f.object(), frozen.inputObjectId()); assertEquals("IMAGE", frozen.inputKind());
        sql("UPDATE plan_shot SET prompt='后来改过的文本' WHERE id=" + f.shot());
        var input = inputs.input(f.user(), frozen, catalog.model(299), com.vimix.workbench.service.media.MediaAdapter.Kind.VIDEO, root);
        assertEquals(quote.units().getFirst().prompt(), input.prompt()); assertTrue(input.prompt().startsWith("原始画面"));
        assertFalse(input.prompt().contains("后来改过的文本")); assertEquals(storage.path(storage.object(f.object())), input.inputImage());
        assertEquals(3000, authorizations.find(tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow()).orElseThrow().maxMicro());
        var redo = generation.redoShot(f.user(), f.shot(), new ConfirmRequest("redo-video", null, null, quote.totalMicro(),
                "VIDEOS", List.of(new ImageSelection(f.shot(), f.candidate()))));
        assertEquals("REDO_SHOT", redo.taskType());
        assertEquals(List.of("VIDEO"), tasks.steps(redo.id()).stream().map(s -> s.stepType()).toList());
        assertTrue(tasks.taskAuthorization(redo.id(), "IMAGE").isEmpty());
    }

    @Test
    void discardedExpiredForeignAndWrongShotImagesNeverAuthorizeVideo() throws Exception {
        var f = fixture(true); var other = fixture(true);
        for (long id : List.of(other.candidate(), f.candidate())) {
            if (id == f.candidate()) sql("UPDATE candidate SET status='DISCARDED' WHERE id=" + id);
            assertThrows(BusinessException.class, () -> review.validate(f.user(), f.plan(), f.shot(), id));
        }
        sql("UPDATE candidate SET status='AVAILABLE',expires_at='2020-01-01' WHERE id=" + f.candidate());
        assertThrows(BusinessException.class, () -> review.validate(f.user(), f.plan(), f.shot(), f.candidate()));
        assertThrows(BusinessException.class, () -> review.validate(other.user(), other.plan(), other.shot() + 1, other.candidate()));
    }

    @Test
    void oneImageEditKeepsOriginalAndCreatesOneImageWithNewPrompt() throws Exception {
        var f = fixture(true);
        var quote = edits.quote(f.user(), f.candidate(), new CandidateImageEditService.QuoteRequest("背景换为纯白", null));
        var task = edits.redo(f.user(), f.candidate(), new CandidateImageEditService.RedoRequest("背景换为纯白", "edit-one", quote.totalMicro(), null));
        assertEquals("REDO_SHOT", task.taskType()); assertEquals(1, tasks.steps(task.id()).size());
        var step = tasks.steps(task.id()).get(0); var frozen = generationInputs.find(step.id()).orElseThrow();
        assertEquals("IMAGE", step.stepType()); assertEquals("IMAGES", frozen.stage());
        assertEquals("背景换为纯白", frozen.prompt()); assertEquals(f.candidate(), frozen.sourceCandidateId());
        assertTrue(tasks.taskAuthorization(task.id(), "VIDEO").isEmpty());
        assertEquals("AVAILABLE", tasks.candidate(f.user(), f.candidate()).orElseThrow().status());
        assertEquals(f.object(), tasks.candidate(f.user(), f.candidate()).orElseThrow().objectId());
        sql("UPDATE candidate SET status='DISCARDED',expires_at='2020-01-01' WHERE id=" + f.candidate());
        assertEquals(task.id(), edits.redo(f.user(), f.candidate(), new CandidateImageEditService.RedoRequest(
                "背景换为纯白", "edit-one", quote.totalMicro(), null)).id(), "原图后来丢弃或到期仍能恢复已提交任务");
    }

    @Test
    void unknownVideoUsesFrozenInputAndRepeatedStartNeverSubmitsAgain() throws Exception {
        var f = fixture(true); review.select(f.user(), f.candidate(), true);
        var quote = generation.quote(f.user(), f.plan(), null, null, "VIDEOS");
        var task = generation.confirm(f.user(), f.plan(), new ConfirmRequest("unknown-video", null, null, quote.totalMicro(),
                "VIDEOS", List.of(new ImageSelection(f.shot(), f.candidate()))));
        var adapter = mock(MediaAdapter.class);
        when(adapter.supports(any())).thenReturn(true);
        when(adapter.submit(any())).thenAnswer(i -> {
            MediaAdapter.Input input = i.getArgument(0);
            assertEquals(quote.units().getFirst().prompt(), input.prompt());
            assertEquals(storage.path(storage.object(f.object())), input.inputImage());
            throw new MediaAdapter.UnknownResultException("本机模拟结果未知", "original-provider-task");
        });
        var actual = new GenerationRunner(tasks, projects, plans, generationInputs, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, clock, completion());
        actual.start(task.id()); actual.start(task.id());
        assertEquals("UNKNOWN", tasks.find(task.id()).orElseThrow().status());
        assertEquals("original-provider-task", tasks.steps(task.id()).get(0).providerTaskId());
        assertEquals("RECONCILING", billing.authorization(tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow()).status());
        verify(adapter, times(1)).submit(any()); verify(adapter, never()).poll(any(), any());
    }

    @Test
    void oldUnknownClosedByAdministratorReleasesInputsWithoutProviderResubmission() throws Exception {
        var f = fixture(true); review.select(f.user(), f.candidate(), true);
        var quote = generation.quote(f.user(), f.plan(), null, null, "VIDEOS");
        var task = generation.confirm(f.user(), f.plan(), new ConfirmRequest("closed-old-video", null, null, quote.totalMicro(),
                "VIDEOS", List.of(new ImageSelection(f.shot(), f.candidate()))));
        var adapter = mock(MediaAdapter.class); when(adapter.supports(any())).thenReturn(true);
        when(adapter.submit(any())).thenThrow(new MediaAdapter.UnknownResultException("本机模拟未知", "old-provider-task"));
        var actual = new GenerationRunner(tasks, projects, plans, generationInputs, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, clock, completion());
        actual.start(task.id());
        long authorizationId = tasks.taskAuthorization(task.id(), "VIDEO").orElseThrow();
        sql("UPDATE task_step SET finished_at='2020-01-01 00:00:00' WHERE task_id=" + task.id());
        sql("UPDATE candidate SET status='EXPIRED',expires_at='2020-01-01' WHERE id=" + f.candidate());
        assertTrue(storageObjects.referenceCount(f.object()) > 0);
        assertEquals("RELEASED", billing.waivePending(authorizationId).status());
        long settled = billing.authorization(authorizationId).settledMicro();
        actual.recoverUnknown();
        assertEquals("CANCELLED", tasks.find(task.id()).orElseThrow().status());
        assertEquals("RECONCILIATION_CLOSED", tasks.steps(task.id()).get(0).errorCode());
        assertEquals(0, storageObjects.referenceCount(f.object())); assertTrue(storageObjects.find(f.object()).isEmpty());
        assertEquals(settled, billing.authorization(authorizationId).settledMicro());
        verify(adapter, times(1)).submit(any()); verify(adapter, never()).poll(any(), eq("old-provider-task"));
    }

    @Test
    void authenticatedHttpDefaultsToImagesAndRejectsImplicitVideoConfirmation() throws Exception {
        var f = fixture(true); review.select(f.user(), f.candidate(), true);
        try (var server = http(f.user())) {
            var client = HttpClient.newHttpClient();
            var url = server.base().resolve("/api/v1/plans/" + f.plan() + "/quote");
            assertEquals(401, client.send(HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var response = client.send(HttpRequest.newBuilder(url).header("Authorization", "Bearer owner").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("IMAGES", json.readTree(response.body()).get("data").get("stage").asString());
            var badVideo = client.send(HttpRequest.newBuilder(server.base().resolve("/api/v1/plans/" + f.plan() + "/confirm"))
                    .header("Authorization", "Bearer owner").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"idempotencyKey\":\"http-video\",\"stage\":\"VIDEOS\",\"expectedTotalMicro\":3000}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badVideo.statusCode(), badVideo.body());
            var imageQuote = client.send(HttpRequest.newBuilder(server.base().resolve("/api/v1/candidates/" + f.candidate() + "/image-quote"))
                    .header("Authorization", "Bearer owner").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"prompt\":\"修改背景\"}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, imageQuote.statusCode(), imageQuote.body());
            assertEquals("IMAGE", json.readTree(imageQuote.body()).get("data").get("units").get(0).get("stepType").asString());
        }
    }

    private MediaTaskCompletionService completion() {
        return new MediaTaskCompletionService(tasks, projects, billing, inputs, mock(AdminAuthService.class),
                new TransactionTemplate(manager), clock, new MediaRecoveryProperties(5, 5));
    }

    private record Fixture(long user, long plan, long shot, long candidate, long object) {}

    private Fixture fixture(boolean confirmed) throws Exception {
        var unit = unit(0); long user = unit.userId(), base = user * 1000;
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + base + "," + user
                + ",'SAME_STYLE','分阶段生成','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO plan_version(id,project_id,version_no,status,title,script_text,author,created_at) VALUES ("
                + base + "," + base + ",1,'" + (confirmed ? "CONFIRMED" : "DRAFT") + "','方案','文案','USER',UTC_TIMESTAMP(3))");
        sql("INSERT INTO plan_shot(id,plan_version_id,shot_no,duration_ms,visual,generation_method,prompt) VALUES ("
                + base + "," + base + ",1,1000,'画面','TEXT_TO_VIDEO','原始画面')");
        sql("UPDATE business_task SET project_id=" + base + ",plan_version_id=" + base + " WHERE id=" + unit.taskId());
        sql("INSERT INTO task_step(id,task_id,step_no,step_type,shot_id,status) VALUES (" + base + "," + unit.taskId() + ",1,'IMAGE'," + base + ",'SUCCEEDED')");
        String key = "temporary/" + user + "/aa/" + "a".repeat(64) + ".png";
        sql("INSERT INTO storage_object(id,owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,created_at) VALUES ("
                + base + "," + user + ",'TEMPORARY','" + "a".repeat(64) + "',1,'image/png','" + key + "',UTC_TIMESTAMP(3))");
        Path file = storage.path(storage.object(base)); Files.createDirectories(file.getParent()); Files.write(file, new byte[] { 1 });
        sql("INSERT INTO candidate(id,user_id,project_id,task_id,step_id,shot_no,kind,title,object_id,status,generated_at,expires_at)"
                + " VALUES (" + base + "," + user + "," + base + "," + unit.taskId() + "," + base
                + ",1,'IMAGE','测试图片'," + base + ",'AVAILABLE',UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 DAY))");
        var fixture = new Fixture(user, base, base, base, base);
        when(plans.detail(user, base)).thenAnswer(i -> detail(fixture));
        when(plans.shot(base)).thenAnswer(i -> detail(fixture).shots().get(0));
        when(plans.confirm(user, base)).thenAnswer(i -> {
            sql("UPDATE plan_version SET status='CONFIRMED',confirmed_at=UTC_TIMESTAMP(3) WHERE id=" + base);
            return detail(fixture).plan();
        });
        return fixture;
    }

    private PlanDetail detail(Fixture f) {
        boolean confirmed = scalar("SELECT COUNT(*) FROM plan_version WHERE id=" + f.plan() + " AND status='CONFIRMED'") == 1;
        var plan = new PlanRow(f.plan(), f.plan(), 1, confirmed ? "CONFIRMED" : "DRAFT", "方案", null, "文案", null,
                null, null, null, "USER", false, Instant.EPOCH, confirmed ? Instant.EPOCH : null);
        var shot = new ShotRow(f.shot(), f.plan(), 1, 1000, "画面", null, null, null, "TEXT_TO_VIDEO", "原始画面", null, false);
        return new PlanDetail(plan, List.of(shot), Map.of());
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration {}

    private Server http(long userId) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(userId));
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(PlanController.class, () -> new PlanController(plans, generation));
        context.registerBean(CandidateImageController.class, () -> new CandidateImageController(edits, review));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions,
                mock(AdminAuthService.class), properties), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); } catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    private record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); }
        }
    }
}
