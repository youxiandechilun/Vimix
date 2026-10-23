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

/** 单位拆分：资料图镜头“先编辑出首帧、再图生视频”，参考图贯穿两步并单独计费。 */
class GenerationPlannerTest {

    private static final long USER = 7;
    /** 商品资料：正面 11、侧面 12、背面 13；普通素材图 20。 */
    private static final Map<Long, List<Long>> PROFILE = Map.of(11L, List.of(11L, 12L, 13L), 12L, List.of(11L, 12L, 13L),
            13L, List.of(11L, 12L, 13L));

    private GenerationPlanner planner;
    private ProfileService profiles;

    @BeforeEach
    void setUp() {
        ModelCatalogService catalog = mock(ModelCatalogService.class);
        AssetService assets = mock(AssetService.class);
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
        planner = new GenerationPlanner(catalog, assets, credits, profiles);
    }

    @Test
    void profileImageShotIsEditedIntoFirstFrameThenAnimatedWithReferences() {
        Quote quote = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(11L)));
        assertTrue(quote.blockers().isEmpty(), quote.blockers().toString());
        List<UnitPlan> units = quote.units();
        assertEquals(2, units.size());
        UnitPlan edit = units.get(0);
        assertEquals("IMAGE", edit.stepType());
        assertEquals(11L, edit.inputAssetId());
        assertEquals(List.of(12L, 13L), edit.referenceAssetIds(), "编辑输入除主图外附带资料其他角度");
        assertTrue(edit.prompt().startsWith(GenerationPlanner.EDIT_PROMPT_PREFIX));
        UnitPlan video = units.get(1);
        assertEquals("VIDEO", video.stepType());
        assertTrue(video.fromPreviousImage(), "视频以编辑出的首帧为输入");
        assertNull(video.inputAssetId());
        assertEquals(List.of(11L, 12L, 13L), video.referenceAssetIds());
        assertEquals("画面1", video.prompt());
        assertEquals(1, line(quote, "IMAGE").units(), "编辑图单独按图片计费");
        assertEquals(1, line(quote, "VIDEO").units());
    }

    @Test
    void singlePlainImageIsUsedDirectlyAsFirstFrame() {
        List<UnitPlan> units = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(20L))).units();
        assertEquals(1, units.size());
        assertEquals("VIDEO", units.get(0).stepType());
        assertEquals(20L, units.get(0).inputAssetId());
        assertFalse(units.get(0).fromPreviousImage());
    }

    @Test
    void severalBoundImagesAreComposedByEditFirst() {
        List<UnitPlan> units = quote(List.of(shot(1, "IMAGE_TO_VIDEO")), Map.of(1L, List.of(20L, 21L))).units();
        assertEquals(List.of("IMAGE", "VIDEO"), units.stream().map(UnitPlan::stepType).toList());
        assertEquals(List.of(21L), units.get(0).referenceAssetIds());
        assertEquals(List.of(20L, 21L), units.get(1).referenceAssetIds());
    }

    @Test
    void textToVideoWithProfileImageCarriesReferencesAndUnboundShotsStayPlain() {
        Quote quote = quote(List.of(shot(1, "TEXT_TO_VIDEO"), shot(2, "TEXT_TO_VIDEO"), shot(3, "IMAGE_TO_VIDEO")),
                Map.of(1L, List.of(13L)));
        List<UnitPlan> units = quote.units();
        assertEquals(List.of(13L, 11L, 12L), units.get(0).referenceAssetIds());
        assertTrue(units.get(1).referenceAssetIds().isEmpty());
        assertEquals(List.of("IMAGE", "VIDEO"), units.subList(2, 4).stream().map(UnitPlan::stepType).toList());
        assertNull(units.get(2).inputAssetId(), "未绑定素材的图生视频仍先文生首帧");
        assertEquals(1, line(quote, "IMAGE").units());
        assertEquals(3, line(quote, "VIDEO").units());
    }

    @Test
    void referencesAreCappedAtSeven() {
        when(profiles.imageGroups(USER)).thenReturn(Map.of(30L, List.of(30L, 31L, 32L, 33L, 34L, 35L, 36L, 37L, 38L)));
        List<UnitPlan> units = quote(List.of(shot(1, "TEXT_TO_VIDEO")), Map.of(1L, List.of(30L))).units();
        assertEquals(GenerationPlanner.MAX_REFERENCES, units.get(0).referenceAssetIds().size());
        assertEquals(30L, units.get(0).referenceAssetIds().get(0));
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
