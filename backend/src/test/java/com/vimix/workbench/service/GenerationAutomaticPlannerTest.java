package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.credit.service.CreditAccountService.CreditSummary;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationPlanner.QuoteLine;
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 自动成片的完整报价和依赖契约；不调用模型、不创建授权、不读写数据库。 */
class GenerationAutomaticPlannerTest {
    private static final long USER = 7;
    private static final long IMAGE_MODEL = 101;
    private static final long VIDEO_MODEL = 202;
    private static final long IMAGE_PRICE = 4_000_000;
    private static final long VIDEO_PRICE = 30_000_000;
    private GenerationPlanner planner;
    private ModelCatalogService catalog;
    private CreditAccountService credits;
    private GenerationReviewService review;

    @BeforeEach
    void services() {
        catalog = mock(ModelCatalogService.class);
        credits = mock(CreditAccountService.class);
        review = mock(GenerationReviewService.class);
        var assets = mock(AssetService.class);
        var profiles = mock(ProfileService.class);
        when(profiles.imageGroups(USER)).thenReturn(Map.of(11L, List.of(11L, 12L, 13L)));
        when(assets.byIds(eq(USER), anyList())).thenAnswer(call -> call.<List<Long>>getArgument(1).stream()
                .map(id -> new AssetListRow(id, "IMAGE", "商品图" + id, null, id, null, "UPLOAD", 1L,
                        "image/png", 8, 8, null, Instant.EPOCH)).toList());
        when(credits.summary(USER)).thenReturn(new CreditSummary(50_000_000, 0, 0, 50_000_000, 0, 0, List.of()));
        model(Kind.IMAGE, "openai-image", "text,image", null);
        model(Kind.VIDEO, "yuanai-video", "text,image", 6);
        planner = new GenerationPlanner(catalog, assets, credits, profiles, review);
    }

    @Test
    void autoQuotesOneGeneratedImageForEachVideoInShotOrder() {
        var shots = List.of(shot(3, 6000), shot(1, 3000), shot(2, 4500));
        Quote quote = quote("AUTO", shots, Map.of(1L, List.of(11L)));
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        assertEquals("AUTO", quote.stage());
        assertEquals(List.of("IMAGE", "VIDEO", "IMAGE", "VIDEO", "IMAGE", "VIDEO"),
                quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(1L, 1L, 2L, 2L, 3L, 3L), quote.units().stream().map(UnitPlan::shotId).toList());
        for (int i = 0; i < 3; i++) {
            UnitPlan image = quote.units().get(i * 2);
            UnitPlan video = quote.units().get(i * 2 + 1);
            assertNull(image.dependencyStepNo());
            assertEquals("DIRECT", image.inputMode());
            assertEquals(image.stepNo(), video.dependencyStepNo());
            assertEquals(image.shotId(), video.shotId(), "每段使用本镜生成图片，不能串到前一镜");
            assertEquals("GENERATED_IMAGE", video.inputMode());
            assertEquals("IMAGE_TO_VIDEO", video.method());
            assertTrue(video.prompt().startsWith("镜头" + video.shotNo()));
            assertNull(video.inputCandidateId(), "自动链在执行时绑定依赖结果，不依赖旧审核候选");
        }
        UnitPlan first = quote.units().getFirst();
        assertEquals("IMAGE_EDIT", first.method());
        assertEquals(11L, first.inputAssetId());
        assertEquals(List.of(12L, 13L), first.referenceAssetIds());
        assertTrue(first.prompt().contains("使用全部输入参考素材"));
        assertEquals("TEXT_TO_IMAGE", quote.units().get(2).method());
        verifyNoInteractions(review);
    }

    @Test void boundReplacementSceneOverridesNarrativeRoomLabelsInFrozenImageAndVideoPromptsOnly() {
        var e=new com.vimix.workbench.model.VideoExecution("REBUILD","有日常陈设的居家空间","固定机位","人在有日常陈设的居家空间前倾",
                "前倾未抓袖","后退抓住上臂袖口并站稳",true,List.of(),List.of(),List.of("实际后退并捏住袖口"),
                new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT","有日常陈设的居家空间","有日常陈设的居家空间","","抬身","退到展示位",null));
        var shot=withExecution(shot(1,4010),e,null);String original=e.json();
        var baseline=quote("SMART",List.of(shot),Map.of(1L,List.of(11L,22L)));
        var canvas=mock(ElementCanvasService.class);var view=mock(ElementCanvasService.CanvasView.class);
        var element=mock(ElementCanvasService.ElementView.class);var source=mock(com.vimix.analysis.model.AnalysisModels.VideoElement.class);
        var replacement=mock(ElementCanvasService.Replacement.class);
        when(source.type()).thenReturn("SCENE");when(element.element()).thenReturn(source);when(element.action()).thenReturn("REPLACE");
        when(element.replacement()).thenReturn(replacement);when(replacement.assetIds()).thenReturn(List.of(22L));
        when(view.source()).thenReturn("REFERENCE");when(view.elements()).thenReturn(List.of(element));when(canvas.view(USER,1)).thenReturn(view);
        org.springframework.test.util.ReflectionTestUtils.setField(planner,"elementCanvas",canvas);
        var compiled=quote("SMART",List.of(shot),Map.of(1L,List.of(11L,22L)));
        assertEquals(baseline.totalMicro(),compiled.totalMicro());assertEquals(baseline.lines(),compiled.lines());
        for(var unit:compiled.units()){
            assertTrue(unit.prompt().contains("【用户已替换本镜场景】"));assertTrue(unit.prompt().contains("素材22"));
            assertFalse(unit.prompt().contains("有日常陈设的居家空间"));
            assertTrue(unit.prompt().contains(unit.stepType().equals("IMAGE")?"前倾未抓袖":"后退抓住上臂袖口并站稳"));
            assertEquals(original,unit.executionJson(),"真实原方案与连续性键不被编译器重写");
        }
        assertEquals(original,shot.executionJson());
        when(element.action()).thenReturn("KEEP");
        assertEquals(baseline.units(),quote("SMART",List.of(shot),Map.of(1L,List.of(11L,22L))).units());
        when(element.action()).thenReturn("REPLACE");
        var unbound=quote("SMART",List.of(shot),Map.of(1L,List.of(11L)));
        assertTrue(unbound.units().stream().noneMatch(u->u.prompt().contains("【用户已替换本镜场景】")),"不能将其他镜头的场景强加给本镜");
    }

    @Test
    void continuousQuotesOneFirstImageThenChainsEachVideoToThePreviousVideo() {
        Quote quote = quote("CONTINUOUS", List.of(shot(3, 6000), shot(1, 3000), shot(2, 4500)),
                Map.of(1L, List.of(11L), 2L, List.of(11L)));
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        assertEquals("CONTINUOUS", quote.stage());
        assertEquals(List.of("IMAGE", "VIDEO", "VIDEO", "VIDEO"), quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(1L, 1L, 2L, 3L), quote.units().stream().map(UnitPlan::shotId).toList());
        List<UnitPlan> videos = quote.units().subList(1, 4);
        assertEquals(List.of(1, 2, 3), videos.stream().map(UnitPlan::dependencyStepNo).toList());
        assertEquals(List.of("GENERATED_IMAGE", "PREVIOUS_VIDEO_LAST_FRAME", "PREVIOUS_VIDEO_LAST_FRAME"),
                videos.stream().map(UnitPlan::inputMode).toList());
        assertEquals(List.of(3000, 4500, 6000), videos.stream().map(UnitPlan::durationMs).toList());
        assertTrue(videos.stream().allMatch(unit -> "IMAGE_TO_VIDEO".equals(unit.method())));
        assertTrue(videos.stream().allMatch(unit -> unit.inputAssetId() == null && unit.inputCandidateId() == null));
        assertTrue(videos.stream().allMatch(unit -> unit.referenceAssetIds().isEmpty()),
                "续接只用依赖结果的首帧或末帧，后续镜头素材不能替代连续输入");
        verifyNoInteractions(review);
    }

    @ParameterizedTest
    @CsvSource({"AUTO,3,102000000,52000000", "CONTINUOUS,1,94000000,44000000"})
    void oneQuoteIncludesTheEntireImageAndVideoCost(String stage, int images, long total, long shortfall) {
        Quote quote = quote(stage, List.of(shot(1, 2000), shot(2, 4000), shot(3, 6000)), Map.of());
        assertEquals(2, quote.lines().size(), "一次展示完整图片与视频费用，不能只报价第一阶段");
        QuoteLine image = line(quote, "IMAGE"), video = line(quote, "VIDEO");
        assertEquals(IMAGE_MODEL, image.modelId());
        assertEquals(301, image.priceVersionId());
        assertEquals(images, image.units());
        assertEquals(IMAGE_PRICE * images, image.subtotalMicro());
        assertEquals(VIDEO_MODEL, video.modelId());
        assertEquals(302, video.priceVersionId());
        assertEquals(3, video.units());
        assertEquals(VIDEO_PRICE * 3, video.subtotalMicro(), "视频按成功条计价，不能按秒重复乘费率");
        assertEquals(total, quote.totalMicro());
        assertEquals(50_000_000, quote.availableMicro());
        assertEquals(shortfall, quote.shortfallMicro());
        verify(catalog).resolve(USER, Kind.IMAGE, IMAGE_MODEL);
        verify(catalog).resolve(USER, Kind.VIDEO, VIDEO_MODEL);
        verifyNoMoreInteractions(catalog);
        verify(credits).summary(USER);
        verifyNoMoreInteractions(credits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void dependencyGeneratedInputsStillRequireImageToVideoCapability(String stage) {
        model(Kind.VIDEO, "yuanai-video", "text,video", 6);
        Quote quote = quote(stage, List.of(shot(1, 3000), shot(2, 3000)), Map.of());
        assertTrue(quote.blockers().stream().anyMatch(message -> message.contains("不支持图生视频")),
                "动态依赖尚无candidateId，也必须在授权前检查图片输入能力：" + quote.blockers());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void boundProductFirstFrameRequiresImageEditingCapability(String stage) {
        model(Kind.IMAGE, "openai-image", "text", null);
        Quote quote = quote(stage, List.of(shot(1, 3000)), Map.of(1L, List.of(11L)));
        assertTrue(quote.blockers().stream().anyMatch(message -> message.contains("不支持图片编辑")), quote.blockers().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void yuanAiSixSecondLimitAppliesToEverySegmentEvenWhenModelClaimsFifteenSeconds(String stage) {
        model(Kind.VIDEO, "yuanai-video", "text,image", 15);
        Quote valid = quote(stage, List.of(shot(1, 6000), shot(2, 6000)), Map.of());
        assertTrue(valid.blockers().isEmpty(), valid.blockers().toString());
        Quote invalid = quote(stage, List.of(shot(1, 6000), shot(2, 6001)), Map.of());
        assertTrue(invalid.blockers().stream().anyMatch(message -> message.contains("镜头 2") && message.contains("6 秒上限")),
                invalid.blockers().toString());
        assertEquals(6001, invalid.units().getLast().durationMs(), "不能静默截短已报价的方案");
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void configuredShorterVideoLimitIsNotExpandedByAutomaticMode(String stage) {
        model(Kind.VIDEO, "openai-video", "text,image", 4);
        Quote quote = quote(stage, List.of(shot(1, 4000), shot(2, 4001)), Map.of());
        assertTrue(quote.blockers().stream().anyMatch(message -> message.contains("镜头 2") && message.contains("4 秒上限")),
                quote.blockers().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void yuanAiReferenceNormalizationPreservesDependencyAndInputMode(String stage) {
        Quote quote = quote(stage, List.of(shot(1, 3000), shot(2, 3000)), Map.of(1L, List.of(11L)));
        List<UnitPlan> videos = quote.units().stream().filter(unit -> "VIDEO".equals(unit.stepType())).toList();
        assertTrue(videos.stream().allMatch(unit -> unit.referenceAssetIds().isEmpty()));
        assertEquals(1, videos.getFirst().dependencyStepNo());
        assertEquals("GENERATED_IMAGE", videos.getFirst().inputMode());
        assertEquals("AUTO".equals(stage) ? 3 : 2, videos.getLast().dependencyStepNo());
        assertEquals("AUTO".equals(stage) ? "GENERATED_IMAGE" : "PREVIOUS_VIDEO_LAST_FRAME", videos.getLast().inputMode());
        assertEquals(List.of(12L, 13L), quote.units().getFirst().referenceAssetIds(),
                "商品多角度图在图片阶段合入，清理视频参考图不能清理图片输入");
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void unavailableImageModelBlocksTheWholeChainWithoutChoosingAnotherModel(String stage) {
        when(catalog.resolve(USER, Kind.IMAGE, IMAGE_MODEL)).thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "图片模型已停用"));
        Quote quote = quote(stage, List.of(shot(1, 3000)), Map.of());
        assertTrue(quote.blockers().stream().anyMatch(message -> message.contains("图片模型已停用")));
        assertEquals(List.of("VIDEO"), quote.lines().stream().map(QuoteLine::kind).toList());
        verify(catalog).resolve(USER, Kind.IMAGE, IMAGE_MODEL);
        verify(catalog).resolve(USER, Kind.VIDEO, VIDEO_MODEL);
        verifyNoMoreInteractions(catalog);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void emptyPlanCannotBecomeAFreeAutomaticRun(String stage) {
        Quote quote = quote(stage, List.of(), Map.of());
        assertFalse(quote.blockers().isEmpty());
        assertTrue(quote.units().isEmpty());
        assertTrue(quote.lines().isEmpty());
        assertEquals(0, quote.totalMicro());
        verifyNoInteractions(catalog, review);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "CONTINUOUS"})
    void staticImagePlansCannotEnterAutomaticVideoMode(String stage) {
        var shots = List.of(shot(1, 3000));
        PlanDetail plan = detail(shots, Map.of(), "IMAGE");
        BusinessException error = assertThrows(BusinessException.class,
                () -> planner.quote(USER, plan, shots, IMAGE_MODEL, VIDEO_MODEL, stage, Map.of()));
        assertEquals(ErrorCode.BAD_REQUEST, error.code());
        verifyNoInteractions(catalog, review, credits);
    }

    private void model(Kind kind, String protocol, String inputs, Integer duration) {
        long id = kind == Kind.IMAGE ? IMAGE_MODEL : VIDEO_MODEL;
        ModelRow model = new ModelRow(id, "model-" + id, "模型" + id, kind.name(), protocol,
                "fixture", "https://fixture.invalid/v1", "FIXTURE_KEY", "model-" + id, false,
                null, null, null, inputs, duration, false, null, true, false, false, null, null);
        PriceRow price = new PriceRow(kind == Kind.IMAGE ? 301 : 302, id, 1, null, null, null, null,
                kind == Kind.IMAGE ? IMAGE_PRICE : VIDEO_PRICE, null, Instant.EPOCH, true, Instant.EPOCH);
        when(catalog.resolve(USER, kind, id)).thenReturn(new Resolved(model, price, "USER"));
    }

    private Quote quote(String stage, List<ShotRow> shots, Map<Long, List<Long>> bindings) {
        return planner.quote(USER, detail(shots, bindings, "VIDEO"), shots, IMAGE_MODEL, VIDEO_MODEL, stage, Map.of());
    }

    @Test void newCharacterReferenceCannotBeLostInPreviousLastFrameChain() {
        Quote quote=quote("CONTINUOUS",List.of(shot(1,3000),shot(2,3000),shot(3,3000)),
                Map.of(1L,List.of(21L),2L,List.of(21L,20L),3L,List.of(21L,20L)));
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(List.of("IMAGE","VIDEO","IMAGE","VIDEO","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        UnitPlan rebuilt=quote.units().get(2);
        assertEquals("PREVIOUS_VIDEO_LAST_FRAME",rebuilt.inputMode()); assertEquals(2,rebuilt.dependencyStepNo());
        assertEquals(List.of(21L,20L),rebuilt.referenceAssetIds(),"新人物图和旧人物参考必须实际进入新首帧");
        assertEquals("GENERATED_IMAGE",quote.units().get(3).inputMode());
        assertEquals("PREVIOUS_VIDEO_LAST_FRAME",quote.units().get(4).inputMode());
    }

    @Test void smartModeUsesSceneCameraAndExplicitTransitionAndIncludesSpeechUnits() {
        var first=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","中景","人物甲站在桌前","双手自然垂下","拿起杯子",true,List.of(),List.of(),List.of("杯子被完整拿起"));
        var same=new com.vimix.workbench.model.VideoExecution("CONTINUE","工作室","中景","手持杯子","拿起杯子","杯子放回桌面",true,List.of(),List.of(),List.of("不回跳"));
        var changed=new com.vimix.workbench.model.VideoExecution("CONTINUE","展厅","近景","两人对话","转身","点头",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("人物乙","alloy","欢迎。",100,2500,"SYNTHESIZED","OFFSCREEN_DIALOGUE")),List.of(),List.of("两个人物均匹配参考"));
        List<ShotRow> shots=List.of(withExecution(shot(1,3000),first,null),withExecution(shot(2,3000),same,null),withExecution(shot(3,3000),changed,"欢迎。"));
        var model=new ModelRow(303,"speech","本机配音","SPEECH","openai-speech","local",null,null,"qwen",false,null,null,null,"text",null,false,null,true,false,false,null,null);
        var price=new PriceRow(304,303,1,null,null,null,null,1000L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(USER,Kind.SPEECH,null)).thenReturn(new Resolved(model,price,"USER"));
        Quote quote=quote("SMART",shots,Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(List.of("IMAGE","VIDEO","VIDEO","SPEECH","IMAGE","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals("PREVIOUS_VIDEO_LAST_FRAME",quote.units().get(2).inputMode());
        assertEquals("PREVIOUS_VIDEO_LAST_FRAME",quote.units().get(4).inputMode(),"换场景先用前帧维持身份再重新建立首帧");
        assertEquals("GENERATED_IMAGE",quote.units().getLast().inputMode());
        assertEquals("欢迎。",quote.units().get(3).prompt()); assertEquals(2400,quote.units().get(3).durationMs());
        assertEquals(1,line(quote,"SPEECH").units());
    }
    @Test void stoppedLocalSpeechBlocksTheWholeAutomaticQuoteBeforeAnySupplierSubmission() {
        var availability=mock(com.vimix.audio.service.LocalSpeechAvailability.class);
        org.springframework.test.util.ReflectionTestUtils.setField(planner,"speechAvailability",availability);
        var model=new ModelRow(303,"speech","本机配音","SPEECH","openai-speech","local",null,null,"qwen",false,null,null,null,"text",null,false,null,true,false,false,null,null);
        var price=new PriceRow(304,303,1,null,null,null,null,0L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(USER,Kind.SPEECH,null)).thenReturn(new Resolved(model,price,"USER"));
        when(availability.problem(model)).thenReturn("本机口播服务未运行，请启动后重新确认");
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","中景","站在桌前","站立","点头",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("人物甲","ash","你好。",0,2500,"SYNTHESIZED","NARRATION")),List.of(),List.of());
        Quote quote=quote("SMART",List.of(withExecution(shot(1,3000),execution,"你好。")),Map.of());
        assertTrue(quote.blockers().stream().anyMatch(text->text.contains("本机口播服务未运行")));
        assertEquals(0,line(quote,"SPEECH").subtotalMicro());
        when(availability.problem(model)).thenReturn(null);
        assertTrue(quote("SMART",List.of(withExecution(shot(1,3000),execution,"你好。")),Map.of()).blockers().isEmpty());
    }
    @Test void nativeOnScreenDialogueDoesNotCreateOrQuoteASecondSpeechVoice() {
        var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","近景","正面站立","站立","点头",false,
                List.of(new com.vimix.workbench.model.VideoExecution.Speech("人物甲","","你好。",0,2000,"NATIVE","DIALOGUE")),List.of(),List.of());
        Quote quote=quote("SMART",List.of(withExecution(shot(1,3000),execution,"你好。")),Map.of());
        assertTrue(quote.blockers().isEmpty()); assertEquals(List.of("IMAGE","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertFalse(quote.lines().stream().anyMatch(l->l.kind().equals("SPEECH")));
        verify(catalog,never()).resolve(eq(USER),eq(Kind.SPEECH),any());
    }
    @Test void manualVideoStageAlsoExecutesAndQuotesNarrationAndRejectsUnconditionedLipSync() {
        var model=new ModelRow(303,"speech","本机配音","SPEECH","openai-speech","local",null,null,"qwen",false,null,null,null,"text",null,false,null,true,false,false,null,null);
        var price=new PriceRow(304,303,1,null,null,null,null,1000L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(USER,Kind.SPEECH,null)).thenReturn(new Resolved(model,price,"USER"));
        for (String kind:List.of("NARRATION","OFFSCREEN_DIALOGUE","DIALOGUE")) {
            var execution=new com.vimix.workbench.model.VideoExecution("REBUILD","工作室","近景","站立","站立","点头",false,
                    List.of(new com.vimix.workbench.model.VideoExecution.Speech("人物甲","ash","你好。",0,2000,"SYNTHESIZED",kind)),List.of(),List.of());
            var shots=List.of(withExecution(shot(1,3000),execution,"你好。"));
            Quote quote=planner.quote(USER,detail(shots,Map.of(),"VIDEO"),shots,IMAGE_MODEL,VIDEO_MODEL,"VIDEOS",Map.of(1L,500L));
            assertEquals(List.of("SPEECH","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
            assertEquals(List.of(1,2),quote.units().stream().map(UnitPlan::stepNo).toList());
            assertEquals(1,line(quote,"VIDEO").units()); assertEquals(1,line(quote,"SPEECH").units());
            assertEquals(500L,quote.units().getLast().inputCandidateId());
            if (kind.equals("DIALOGUE")) assertTrue(quote.blockers().stream().anyMatch(b->b.contains("音频驱动口型")));
            else assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        }
    }
    @Test void travelKeepsThePreviousFrameDespiteTheCameraFollowingIntoANewPlace() {
        var start=new com.vimix.workbench.model.VideoExecution("REBUILD","剑坪","全景","站立","站立","准备走",true,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT","剑坪","剑坪","","交锋结束","放低剑",null));
        var travel=new com.vimix.workbench.model.VideoExecution("CONTINUE","从剑坪到回廊","跟拍","尚在剑坪","剑坪起步","跨进回廊",true,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("TRAVEL","剑坪","回廊","石台→石阶→门槛","退让后离开","抵达回廊",null));
        var arrived=new com.vimix.workbench.model.VideoExecution("REBUILD","回廊","中景","已抵达的同一站位","刚走入","继续说话",true,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("CUT","回廊","回廊","","前镜已到达","对话", "前镜已跨过门槛后换为中景"));
        var shots=List.of(withExecution(shot(1,3000),start,null),withExecution(shot(2,5000),travel,null),withExecution(shot(3,3000),arrived,null));
        var quote=quote("SMART",shots,Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(List.of("IMAGE","VIDEO","VIDEO","IMAGE","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(2,quote.units().get(2).dependencyStepNo());
        assertEquals("PREVIOUS_VIDEO_LAST_FRAME",quote.units().get(2).inputMode());
        assertTrue(quote.units().get(2).prompt().contains("石台→石阶→门槛"));
        assertTrue(quote.units().get(3).prompt().contains("首帧所在场景：回廊"));
    }
    @Test void automaticAndManualQuotesRejectAnUnbridgedChangeOfLocationBeforeAnyCharge() {
        var shots=List.of("剑坪","回廊").stream().map(scene->{
            int n=scene.equals("剑坪")?1:2;
            var e=new com.vimix.workbench.model.VideoExecution("REBUILD",scene,"中景","站立","站立","点头",true,List.of(),List.of(),List.of(),
                    new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT",scene,scene,"","","",null));
            return withExecution(shot(n,3000),e,null);
        }).toList();
        for(String stage:List.of("SMART","AUTO","CONTINUOUS","IMAGES","VIDEOS")) {
            var quote=planner.quote(USER,detail(shots,Map.of(),"VIDEO"),shots,IMAGE_MODEL,VIDEO_MODEL,stage,Map.of(1L,501L,2L,502L));
            assertTrue(quote.blockers().stream().anyMatch(b->b.contains("未承接前镜终点")),stage);
        }
    }
    @Test void declaredDirectActionDoesNotRebuildForParaphrasedSceneOrCameraDescriptions() {
        var first=new com.vimix.workbench.model.VideoExecution("REBUILD","剑坪宽景","西南侧平视","站立","站立","行走",true,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT","剑坪","剑坪","","发现拦路","走近",null));
        var next=new com.vimix.workbench.model.VideoExecution("CONTINUE","剑坪中的连续动作","沿原轴线继续跟随，保持站位","继续走","正在走近","护住同伴",true,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT","剑坪","剑坪","","前镜走近","护住同伴",null));
        var quote=quote("SMART",List.of(withExecution(shot(1,3000),first,null),withExecution(shot(2,3000),next,null)),Map.of());
        assertTrue(quote.blockers().isEmpty());
        assertEquals(List.of("IMAGE","VIDEO","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
    }
    @Test void aDeclaredCutRebuildsEvenWhenCameraTextAndIncorrectContinueFlagAreUnchanged() {
        var direct=new com.vimix.workbench.model.VideoExecution("REBUILD","房间","中景","站立","站立","点头",false,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("DIRECT","房间","房间","","","",null));
        var cut=new com.vimix.workbench.model.VideoExecution("CONTINUE","房间","中景","次日坐着","次日坐着","阅读",false,List.of(),List.of(),List.of(),
                new com.vimix.workbench.model.VideoExecution.Continuity("CUT","房间","房间","","次日","阅读","用户明确要求次日同一房间"));
        var quote=quote("SMART",List.of(withExecution(shot(1,3000),direct,null),withExecution(shot(2,3000),cut,null)),Map.of());
        assertTrue(quote.blockers().isEmpty());
        assertEquals(List.of("IMAGE","VIDEO","IMAGE","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertTrue(quote.units().get(2).prompt().contains("用户明确要求次日同一房间"));
    }
    private ShotRow withExecution(ShotRow s,com.vimix.workbench.model.VideoExecution e,String copy) {
        return new ShotRow(s.id(),s.planVersionId(),s.shotNo(),s.durationMs(),s.visual(),copy,s.subtitle(),s.audioNote(),s.generationMethod(),s.prompt(),s.sourceRange(),s.needsUpdate(),e.json());
    }

    private static PlanDetail detail(List<ShotRow> shots, Map<Long, List<Long>> bindings, String outputKind) {
        PlanRow plan = new PlanRow(100, 1, 1, "CONFIRMED", "方案", null, "", null, null, null, null,
                "AGENT", false, Instant.EPOCH, Instant.EPOCH, outputKind);
        return new PlanDetail(plan, shots, bindings);
    }

    private static ShotRow shot(int no, int duration) {
        return new ShotRow(no, 100, no, duration, "画面" + no, null, null, null, "TEXT_TO_VIDEO", "镜头" + no, null, false);
    }

    private static QuoteLine line(Quote quote, String kind) {
        return quote.lines().stream().filter(line -> kind.equals(line.kind())).findFirst().orElseThrow();
    }
}
