package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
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
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 图片与视频独立计费，并要求视频明确绑定审核图。 */
class GenerationPlannerTest {

    private static final long USER = 7;
    /** 商品资料：正面 11、侧面 12、背面 13；普通素材图 20。 */
    private static final Map<Long, List<Long>> PROFILE = Map.of(11L, List.of(11L, 12L, 13L), 12L, List.of(11L, 12L, 13L),
            13L, List.of(11L, 12L, 13L));

    private GenerationPlanner planner;
    private ProfileService profiles;
    private ModelCatalogService catalog;
    private AssetService assets;

    @BeforeEach
    void setUp() {
        catalog = mock(ModelCatalogService.class);
        assets = mock(AssetService.class);
        CreditAccountService credits = mock(CreditAccountService.class);
        profiles = mock(ProfileService.class);
        when(profiles.imageGroups(USER)).thenReturn(PROFILE);
        when(assets.byIds(eq(USER), anyList())).thenAnswer(inv -> inv.<List<Long>>getArgument(1).stream()
                .map(id -> new AssetListRow(id, "IMAGE", "图" + id, null, id, null, "UPLOAD", 1L, "image/png", 8, 8, null,
                        Instant.EPOCH))
                .toList());
        when(credits.summary(USER)).thenReturn(new CreditSummary(0, 0, 0, 1_000_000_000L, 0, 0, List.of()));
        when(catalog.resolve(anyLong(), any(Kind.class), any())).thenAnswer(inv -> {
            Kind kind = inv.getArgument(1);
            ModelRow model = new ModelRow(kind == Kind.IMAGE ? 1 : 2, "m", "模型", kind.name(), "openai-" + kind.name().toLowerCase(),
                    "relay", "http://x", "K", "m", true, null, null, null, "text,image", 15, false, null, true, true, false,
                    null, null);
            PriceRow price = new PriceRow(3, model.id(), 1, null, null, null, null, kind == Kind.IMAGE ? 4_000_000L : 30_000_000L,
                    null, Instant.EPOCH, true, Instant.EPOCH);
            return new Resolved(model, price, "DEFAULT");
        });
        planner = new GenerationPlanner(catalog, assets, credits, profiles, mock(GenerationReviewService.class));
    }

    @Test
    void profileImageShotOnlyGeneratesImageBeforeReview() {
        Quote quote = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(11L)));
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        List<UnitPlan> units = quote.units();
        assertEquals(1, units.size());
        UnitPlan edit = units.get(0);
        assertEquals("IMAGE", edit.stepType());
        assertEquals(11L, edit.inputAssetId());
        assertEquals(List.of(12L, 13L), edit.referenceAssetIds(), "编辑输入除主图外附带资料其他角度");
        assertTrue(edit.prompt().contains("使用全部输入参考素材"));
        assertFalse(edit.fromPreviousImage());
        assertEquals(1, line(quote, "IMAGE").units(), "编辑图单独按图片计费");
        assertEquals(1, quote.lines().size());
        assertEquals("IMAGES", quote.stage());
    }

    @Test
    void plainImageStillGeneratesInspectableFrameBeforeVideo() {
        List<UnitPlan> units = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(20L))).units();
        assertEquals(1, units.size());
        assertEquals("IMAGE", units.get(0).stepType());
        assertEquals(20L, units.get(0).inputAssetId());
        assertFalse(units.get(0).fromPreviousImage());
    }

    @Test
    void directVideoUsesExactSingleUserImageAndOnlyBillsVideo() {
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"));
        var quote=planner.quote(USER,detail(shots,Map.of(1L,List.of(11L))),shots,null,null,"DIRECT_VIDEO",Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(List.of("VIDEO"),quote.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
        assertEquals(List.of("VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(11L,quote.units().getFirst().inputAssetId());
        assertEquals("DIRECT",quote.units().getFirst().inputMode());
        assertTrue(quote.units().getFirst().referenceAssetIds().isEmpty(),"不要自动附加资料其他角度");
        assertNull(quote.review(),"单视频不包含额外验收费用");
        var old=planner.quote(USER,detail(shots,Map.of(1L,List.of(11L))),shots,null,null,"SMART",Map.of());
        assertEquals(List.of("IMAGE","VIDEO"),old.units().stream().map(UnitPlan::stepType).toList());
    }

    @Test
    void directVideoRejectsExtraOrMissingImagesAndModelWithoutImageCapability() {
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"));
        assertFalse(planner.quote(USER,detail(shots,Map.of(1L,List.of(20L,21L))),shots,null,null,"DIRECT_VIDEO",Map.of()).blockers().isEmpty());
        assertFalse(planner.quote(USER,detail(shots,Map.of()),shots,null,null,"DIRECT_VIDEO",Map.of()).blockers().isEmpty());
        var model=new ModelRow(2,"video","视频","VIDEO","openai-video","relay","http://x","K","alias",false,
                null,null,null,"text",15,false,null,true,false,false,null,null);
        var price=new PriceRow(3,2,1,null,null,null,null,30_000_000L,null,Instant.EPOCH,true,Instant.EPOCH);
        when(catalog.resolve(USER,Kind.VIDEO,null)).thenReturn(new Resolved(model,price,"USER"));
        var quote=planner.quote(USER,detail(shots,Map.of(1L,List.of(20L))),shots,null,null,"DIRECT_VIDEO",Map.of());
        assertTrue(quote.blockers().stream().anyMatch(x->x.contains("不支持图生视频")));
        var frozenUnit=new UnitPlan(1,"VIDEO",1,1,"IMAGE_TO_VIDEO",null,false,"画面",3000,List.of(),null,null,"DIRECT");
        var retry=planner.quoteRetry(USER,100,List.of(frozenUnit),null,null,"DIRECT_VIDEO",List.of());
        assertTrue(retry.blockers().stream().anyMatch(x->x.contains("不支持图生视频")),"冻结输入续跑也核对图片能力");
    }

    @Test void directVideoSeparatesOptionalFirstFrameAndReferenceInputsWithoutAddingImageFees() {
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"));
        var original=detail(shots,Map.of(1L,List.of(20L,21L)));
        var separated=new PlanDetail(original.plan(),shots,original.shotAssets(),Map.of(1L,11L));
        var quote=planner.quote(USER,separated,shots,null,null,"DIRECT_VIDEO",Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(11L,quote.units().getFirst().inputAssetId());
        assertEquals(List.of(20L,21L),quote.units().getFirst().referenceAssetIds());
        assertEquals(List.of("VIDEO"),quote.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
        for(String method:List.of("TEXT_TO_VIDEO","REFERENCE_TO_VIDEO")) {
            var next=List.of(shot(1,method));
            var result=planner.quote(USER,detail(next,method.equals("TEXT_TO_VIDEO")?Map.of():Map.of(1L,List.of(20L,21L))),next,null,null,"DIRECT_VIDEO",Map.of());
            assertTrue(result.blockers().isEmpty(),result.blockers().toString());
            assertNull(result.units().getFirst().inputAssetId());
            assertEquals(method,result.units().getFirst().method());
            assertEquals(List.of("VIDEO"),result.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
        }
    }

    @Test
    void severalBoundImagesAreComposedByEditFirst() {
        List<UnitPlan> units = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(20L, 21L))).units();
        assertEquals(List.of("IMAGE"), units.stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(21L), units.get(0).referenceAssetIds());
    }

    @Test
    void userReferenceOrderStaysAheadOfAutomaticallyAppendedProfileAngles() {
        List<UnitPlan> units=quote(List.of(shot(1,"IMAGE_TO_VIDEO")),Map.of(1L,List.of(20L,13L,21L))).units();
        assertEquals(20L,units.getFirst().inputAssetId());
        assertEquals(List.of(13L,21L,11L,12L),units.getFirst().referenceAssetIds());
    }

    @Test
    void textToVideoWithProfileImageCarriesReferencesAndUnboundShotsStayPlain() {
        Quote quote = quote(List.of(shot(1, "TEXT_TO_VIDEO"), shot(2, "TEXT_TO_VIDEO"), shot(3, "IMAGE_TO_VIDEO")),
                Map.of(1L, List.of(13L)));
        List<UnitPlan> units = quote.units();
        assertEquals(List.of(11L, 12L), units.get(0).referenceAssetIds());
        assertTrue(units.get(1).referenceAssetIds().isEmpty());
        assertEquals(List.of("IMAGE"), units.subList(2, 3).stream().map(UnitPlan::stepType).toList());
        assertNull(units.get(2).inputAssetId(), "未绑定素材的图生视频仍先文生首帧");
        assertEquals(3, line(quote, "IMAGE").units());
        assertEquals(1, quote.lines().size());
    }

    @Test
    void allReferencesRemainVisibleAndExcessInputsBlockBeforeAuthorization() {
        when(profiles.imageGroups(USER)).thenReturn(Map.of(30L, List.of(30L, 31L, 32L, 33L, 34L, 35L, 36L, 37L, 38L)));
        Quote quote = quote(List.of(shot(1, "TEXT_TO_VIDEO")), Map.of(1L, List.of(30L)));
        List<UnitPlan> units = quote.units();
        assertEquals(8, units.get(0).referenceAssetIds().size());
        assertEquals(31L, units.get(0).referenceAssetIds().get(0));
        assertTrue(quote.blockers().stream().anyMatch(message -> message.contains("4 张输入图上限")));
    }

    @Test
    void videoQuoteOnlyHasVideoUnitsWithExplicitCandidateInputs() {
        var shots = List.of(shot(1, "TEXT_TO_VIDEO"), shot(2, "IMAGE_TO_VIDEO"));
        Quote quote = planner.quote(USER, detail(shots, Map.of()), shots, null, null, "VIDEOS", Map.of(1L, 51L, 2L, 52L));
        assertTrue(quote.blockers().isEmpty());
        assertEquals("VIDEOS", quote.stage());
        assertEquals(List.of("VIDEO", "VIDEO"), quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(51L, 52L), quote.units().stream().map(UnitPlan::inputCandidateId).toList());
        assertEquals(1, quote.lines().size());
        assertEquals("VIDEO", quote.lines().get(0).kind());
        assertTrue(quote.units().stream().noneMatch(UnitPlan::fromPreviousImage));
    }

    @Test
    void videosWithoutEveryImageOrWithVideoConversionAreBlocked() {
        var shots = List.of(shot(1, "VIDEO_TO_VIDEO"), shot(2, "TEXT_TO_VIDEO"));
        Quote quote = planner.quote(USER, detail(shots, Map.of()), shots, null, null, "VIDEOS", Map.of(1L, 51L));
        assertTrue(quote.blockers().stream().anyMatch(s -> s.contains("视频转换")));
        assertTrue(quote.blockers().stream().anyMatch(s -> s.contains("镜头 2")));
        assertEquals(List.of("IMAGE", "IMAGE"), quote(shots, Map.of()).units().stream().map(UnitPlan::stepType).toList());
    }

    @Test
    void editingOneImageCreatesOnlyOneImageUnitUsingThatCandidate() {
        ShotRow shot = shot(2, "IMAGE_TO_VIDEO");
        Quote quote = planner.imageEditQuote(USER, detail(List.of(shot), Map.of()), shot, 89, "只把背景换成白色", null);
        assertEquals(1, quote.units().size());
        assertEquals("IMAGE", quote.units().get(0).stepType());
        assertEquals(89L, quote.units().get(0).inputCandidateId());
        assertEquals("只把背景换成白色", quote.units().get(0).prompt());
        assertEquals(List.of("IMAGE"), quote.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
    }

    @Test
    void yuanAiVideoUsesApprovedImageWithoutAutomaticallyAppendedMaterialReferences() {
        videoModel("yuanai-video", 6);
        var shots = List.of(shot(1, "IMAGE_TO_VIDEO"));
        Quote quote = planner.quote(USER, detail(shots, Map.of(1L, List.of(11L))), shots, null, null,
                "VIDEOS", Map.of(1L, 51L));
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        assertEquals(51L, quote.units().get(0).inputCandidateId());
        assertTrue(quote.units().get(0).referenceAssetIds().isEmpty());
        assertEquals(1, quote.units().size());
        assertEquals("VIDEO", quote.units().get(0).stepType());
    }

    @Test
    void allVideoProtocolsRespectConfiguredDurationLimitBeforeAuthorization() {
        videoModel("openai-video", 5);
        var shots = List.of(longShot(6000));
        Quote quote = planner.quote(USER, detail(shots, Map.of()), shots, null, null, "VIDEOS", Map.of(1L, 51L));
        assertTrue(quote.blockers().stream().anyMatch(s -> s.contains("5 秒上限")), quote.blockers().toString());
    }
    @Test void suppliedStoryboardFramesAreConsumedWithoutAnotherImageChargeAndKeepAuxiliaryReferencesSeparate() {
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"),shot(2,"IMAGE_TO_VIDEO"));
        var original=detail(shots,Map.of(1L,List.of(20L),2L,List.of(21L)));
        var plan=new PlanDetail(original.plan(),shots,original.shotAssets(),Map.of(1L,31L,2L,32L));
        Quote quote=planner.quote(USER,plan,shots,null,null,"SMART",Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(List.of("VIDEO","VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(31L,32L),quote.units().stream().map(UnitPlan::inputAssetId).toList());
        assertEquals(List.of(20L),quote.units().getFirst().referenceAssetIds());
        assertEquals(List.of("VIDEO"),quote.lines().stream().map(GenerationPlanner.QuoteLine::kind).toList());
    }
    @Test void mixedStoryboardOnlyBuildsMissingFramesAndTailContinuationCanFollowAnExplicitFrame() {
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"),shot(2,"IMAGE_TO_VIDEO"));
        var original=detail(shots,Map.of());
        var plan=new PlanDetail(original.plan(),shots,original.shotAssets(),Map.of(1L,31L));
        Quote quote=planner.quote(USER,plan,shots,null,null,"SMART",Map.of());
        assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
        assertEquals(1,quote.units().stream().filter(unit->unit.stepType().equals("IMAGE")).count());
        assertEquals(2,quote.units().stream().filter(unit->unit.stepType().equals("VIDEO")).count());
        assertEquals(31L,quote.units().getFirst().inputAssetId());
    }
    @Test void deletingAnAuxiliaryReferenceAfterPreparationBlocksAutomaticChargeDespiteAValidFirstFrame() {
        when(assets.byIds(eq(USER),anyList())).thenAnswer(inv->inv.<List<Long>>getArgument(1).stream().filter(id->id!=20L)
                .map(id->new AssetListRow(id,"IMAGE","图"+id,null,id,null,"UPLOAD",1L,"image/png",8,8,null,Instant.EPOCH)).toList());
        var shots=List.of(shot(1,"IMAGE_TO_VIDEO"));var original=detail(shots,Map.of(1L,List.of(20L)));
        Quote quote=planner.quote(USER,new PlanDetail(original.plan(),shots,original.shotAssets(),Map.of(1L,31L)),shots,null,null,"SMART",Map.of());
        assertTrue(quote.blockers().stream().anyMatch(message->message.contains("参考图片已不可用")),quote.blockers().toString());
        assertEquals(List.of("VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
    }

    @Test
    void yuanAiNeverInheritsOfficialFifteenSecondLimitEvenIfMisconfigured() {
        videoModel("yuanai-video", 15);
        var shots = List.of(longShot(6001));
        Quote quote = planner.quote(USER, detail(shots, Map.of()), shots, null, null, "VIDEOS", Map.of(1L, 51L));
        assertTrue(quote.blockers().stream().anyMatch(s -> s.contains("6 秒上限")), quote.blockers().toString());
    }

    private void videoModel(String protocol, Integer max) {
        ModelRow model = new ModelRow(2, "video", "视频", "VIDEO", protocol, "relay", "http://x", "K", "alias", false,
                null, null, null, "text,image", max, false, null, true, false, false, null, null);
        PriceRow price = new PriceRow(3, 2, 1, null, null, null, null, 30_000_000L, null, Instant.EPOCH, true, Instant.EPOCH);
        when(catalog.resolve(USER, Kind.VIDEO, null)).thenReturn(new Resolved(model, price, "USER"));
    }

    @Test void studioImageIdentityFreezesParentStepDependencyAndDoesNotUseOldParentReference() {
        var shots=List.of(shot(1,"TEXT_TO_IMAGE"),shot(2,"IMAGE_EDIT"),shot(3,"TEXT_TO_IMAGE"));
        var original=detail(shots,Map.of(2L,List.of(12L)));
        var p=original.plan();var imagePlan=new PlanRow(p.id(),p.projectId(),p.versionNo(),p.status(),p.title(),p.topic(),p.scriptText(),p.voicePlan(),p.subtitlePlan(),
                p.keepNotes(),p.changeNotes(),p.author(),p.isDev(),p.createdAt(),p.confirmedAt(),"IMAGE","2:1");
        var mapping=Map.of(1L,new com.vimix.workbench.model.CreationStudioModels.AssetPlanRow(1,"main",null,"2:1"),
                2L,new com.vimix.workbench.model.CreationStudioModels.AssetPlanRow(2,"look",1L,"2:1"),
                3L,new com.vimix.workbench.model.CreationStudioModels.AssetPlanRow(3,"scene",null,"16:9"));
        var plan=new PlanDetail(imagePlan,shots,original.shotAssets(),Map.of(),mapping);
        var quote=planner.quote(USER,plan,shots,null,null,"IMAGES",Map.of());
        var look=quote.units().get(1);
        assertEquals(1,look.dependencyStepNo());assertEquals("IDENTITY_IMAGE",look.inputMode());assertNull(look.inputAssetId());assertNull(look.inputCandidateId());
        assertEquals(shots.get(1).prompt(),look.prompt());
        assertEquals(List.of(12L),look.referenceAssetIds());assertEquals(3,quote.units().size());assertTrue(quote.blockers().isEmpty(),quote.blockers().toString());
    }

    private static ShotRow longShot(int duration) {
        return new ShotRow(1, 100, 1, duration, "画面", null, null, null, "IMAGE_TO_VIDEO", "提示词", null, false);
    }

    private Quote quote(List<ShotRow> shots, Map<Long, List<Long>> shotAssets) {
        return planner.quote(USER, detail(shots, shotAssets), shots, null, null);
    }

    private static PlanDetail detail(List<ShotRow> shots, Map<Long, List<Long>> shotAssets) {
        PlanRow plan = new PlanRow(100, 1, 1, "CONFIRMED", "方案", null, "", null, null, null, null, "AGENT", false,
                Instant.EPOCH, Instant.EPOCH);
        return new PlanDetail(plan, shots, shotAssets);
    }

    private static ShotRow shot(long id, String method) {
        return new ShotRow(id, 100, (int) id, 3000, "画面", null, null, null, method, "画面" + id, null, false);
    }

    private static GenerationPlanner.QuoteLine line(Quote quote, String kind) {
        return quote.lines().stream().filter(l -> l.kind().equals(kind)).findFirst().orElseThrow();
    }
}
