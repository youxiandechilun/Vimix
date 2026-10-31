package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.AnalysisService.AnalysisView;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.AssetRows.ProfileItemRow;
import com.vimix.asset.model.AssetRows.ProfileRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.ProfileService.ProfileDetail;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.ElementCanvasService.BindRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 画布替换的类型校验与 Agent 读取的替换清单。 */
class ElementCanvasServiceTest {

    private static final long USER = 7;
    private static final long PROJECT = 30;

    private ElementBindingMapper mapper;
    private AssetService assets;
    private ProfileService profiles;
    private ProjectService projects;
    private ReferenceService references;
    private AnalysisService analyses;
    private PlanService plans;
    private ElementCanvasService canvas;
    private final List<ElementBindingRow> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        mapper = mock(ElementBindingMapper.class);
        when(mapper.lockProject(USER, PROJECT)).thenReturn(java.util.Optional.of(PROJECT));
        projects = mock(ProjectService.class);
        references = mock(ReferenceService.class);
        analyses = mock(AnalysisService.class);
        plans = mock(PlanService.class);
        assets = mock(AssetService.class);
        profiles = mock(ProfileService.class);
        StorageService storage = mock(StorageService.class);
        when(storage.signedUrl(1L)).thenReturn("/signed/1");
        when(references.get(USER, 20L)).thenReturn(new ReferenceRow(20, USER, null, "DOUYIN", "v", null, null, "我生气了", null,
                null, null, 9L, "READY", 7400L, null, null, null, null, null, null, null, null, "DONE", false, Instant.EPOCH));
        when(projects.get(USER, PROJECT)).thenReturn(new ProjectRow(PROJECT, USER, null, "REFERENCE", "BOTH", "t", "DRAFT",
                20L, null, null, null, null, Instant.EPOCH, Instant.EPOCH));
        List<VideoElement> elements = List.of(
                new VideoElement("P1", "CHARACTER", "博主", "长发女生", List.of(1, 2), null, null, "frame-1"),
                new VideoElement("G1", "PRODUCT", "手机", "紫色手机壳", List.of(2), null, null, "frame-2"),
                new VideoElement("S1", "SCENE", "卧室", "浅色室内", List.of(1, 2), null, null, null),
                new VideoElement("B1", "PLOT", "开场", "情绪标题", List.of(1), 0.0, 3.0, null),
                new VideoElement("M1", "MUSIC", "背景音乐", "未听辨", List.of(1, 2), null, null, null));
        when(analyses.latestForProject(USER, 20L, PROJECT)).thenReturn(new AnalysisView(new AnalysisRow(11, 20, USER, 2, "PARTIAL", null, "s",
                "{}", null, null, false, false, Instant.EPOCH), new VideoAnalysisReport("c", List.of(), List.of(), null, null,
                List.of(), List.of(), elements, null)));
        when(assets.get(eq(USER), eq(100L))).thenReturn(asset(100, "IMAGE"));
        when(assets.get(eq(USER), eq(200L))).thenReturn(asset(200, "AUDIO"));
        when(profiles.get(USER, 5)).thenReturn(new ProfileDetail(new ProfileRow(5, USER, "PERSON", "出镜主播", null, null,
                Instant.EPOCH, Instant.EPOCH), List.of(new ProfileItemRow(5, 100, "正面", 1, "IMAGE", "正面", 1L))));
        when(profiles.get(USER, 6)).thenReturn(new ProfileDetail(new ProfileRow(6, USER, "PRODUCT", "护手霜", null, null,
                Instant.EPOCH, Instant.EPOCH), List.of(new ProfileItemRow(6, 100, "正面", 1, "IMAGE", "正面", 1L))));
        when(mapper.list(PROJECT)).thenAnswer(inv -> List.copyOf(saved));
        when(mapper.delete(eq(PROJECT), anyString())).thenAnswer(inv -> {
            int before = saved.size();
            saved.removeIf(row -> row.elementId().equals(inv.<String>getArgument(1)));
            return before - saved.size();
        });
        when(mapper.upsert(any(), any())).thenAnswer(inv -> {
            ElementBindingRow row = inv.getArgument(0);
            saved.removeIf(r -> r.elementId().equals(row.elementId()));
            saved.add(row);
            return 1;
        });
        canvas = new ElementCanvasService(mapper, projects, references,
                new ElementCanvasSourceService(references, analyses, plans, assets, storage), assets, profiles, storage,
                Clock.systemUTC(), mock(CreativeStateService.class));
    }

    @Test
    void characterAcceptsPersonProfileButNotProductProfile() {
        canvas.bind(USER, PROJECT, "P1", new BindRequest("REPLACE", null, 5L, null));
        assertEquals(5L, saved.get(0).profileId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> canvas.bind(USER, PROJECT, "P1", new BindRequest("REPLACE", null, 6L, null)));
        assertTrue(ex.getMessage().contains("人物资料"));
    }

    @Test void replacementIntentOverridesIntrinsicDefaultAppearanceWithoutDeletingIndependentProducts(){
        var source=canvas.view(USER,PROJECT);
        var person=new ElementCanvasService.ElementView(new VideoElement("P","CHARACTER","原人物","原人物衣着",List.of(1),null,null,null),"REPLACE",
                new ElementCanvasService.Replacement("ASSET",100L,"用户替换人物","IMAGE",null,null,List.of(100L)),false);
        var wardrobe=new ElementCanvasService.ElementView(new VideoElement("W","PRODUCT","出镜服装","人物原有服装，附属外观",List.of(1),null,null,null),"KEEP",null,false);
        var independent=new ElementCanvasService.ElementView(new VideoElement("G","PRODUCT","展示商品","独立展示的商品及型号",List.of(1),null,null,null),"KEEP",null,false);
        var scene=new ElementCanvasService.ElementView(new VideoElement("S","SCENE","原场景","原布景和装饰",List.of(1),null,null,null),"REPLACE",
                new ElementCanvasService.Replacement("ASSET",101L,"用户替换场景","IMAGE",null,null,List.of(101L)),false);
        var explicit=new ElementCanvasService.ElementView(new VideoElement("E","PRODUCT","指定服装","单独指定的衣着",List.of(1),null,null,null),"REPLACE",
                new ElementCanvasService.Replacement("ASSET",102L,"用户单独指定服装","IMAGE",null,null,List.of(102L)),false);
        var view=new ElementCanvasService.CanvasView(PROJECT,"替换","REFERENCE","REFERENCE",20L,"原片",3000L,source.analysis(),source.report(),null,null,List.of(),List.of(person,wardrobe,independent,scene,explicit),"frozen-r1",null,List.of());
        var brief=canvas.brief(view);var text=brief.toString();
        assertTrue(text.contains("WHOLE_INTRINSIC_APPEARANCE"));assertTrue(text.contains("SOURCE_EVIDENCE_ONLY"));assertTrue(text.contains("DEFAULT_OR_RESET_NOT_A_NEW_EXPLICIT_APPEARANCE_INSTRUCTION"));
        assertTrue(text.contains("默认KEEP不是重新指定原服装或原装饰"));assertTrue(text.contains("独立展示／售卖对象的KEEP商品继续保留"));
        @SuppressWarnings("unchecked")var items=(List<Map<String,Object>>)brief.get("elements");
        assertEquals("KEEP",items.get(1).get("action"));assertEquals("KEEP",items.get(2).get("action"));assertEquals("EXPLICIT_ELEMENT_REPLACEMENT",items.get(4).get("requirementScope"));
        assertEquals(List.of(100L),person.replacement().assetIds());assertEquals("原人物衣着",person.element().description());
        verify(mapper,never()).upsert(any(),any());
    }

    @Test
    void assetTypeMustMatchElement() {
        canvas.bind(USER, PROJECT, "M1", new BindRequest("REPLACE", 200L, null, null));
        assertEquals(200L, saved.get(0).assetId());
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "G1", new BindRequest("REPLACE", 200L, null, null)));
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "M1", new BindRequest("REPLACE", 100L, null, null)));
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "M1", new BindRequest("REPLACE", null, null, "换一首")));
    }

    @Test
    void plotCanBeExcludedAndRestoredWithoutChangingItsReferenceDescription() {
        canvas.bind(USER, PROJECT, "B1", new BindRequest("REPLACE", null, null, "她洗完手涂护手霜"));
        assertEquals("她洗完手涂护手霜", saved.get(0).textValue());
        var removed = canvas.bind(USER, PROJECT, "B1", new BindRequest("REMOVE", null, null, null));
        var plot = removed.elements().stream().filter(item -> item.element().id().equals("B1")).findFirst().orElseThrow();
        assertEquals("REMOVE", plot.action());
        assertEquals("情绪标题", plot.element().description());
        assertEquals("REMOVE", saved.get(0).action());
        assertNull(saved.get(0).assetId());
        var restored = canvas.bind(USER, PROJECT, "B1", new BindRequest("KEEP", null, null, null));
        var original = restored.elements().stream().filter(item -> item.element().id().equals("B1")).findFirst().orElseThrow();
        assertEquals("KEEP", original.action());
        assertEquals("情绪标题", original.element().description());
        assertTrue(saved.isEmpty());
    }

    @Test
    void keepDeletesBindingAndUnknownElementIsRejected() {
        canvas.bind(USER, PROJECT, "S1", new BindRequest("KEEP", null, null, null));
        verify(mapper).delete(PROJECT, "S1");
        verify(mapper, never()).upsert(any(), any());
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "X9", new BindRequest("REMOVE", null, null, null)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void briefListsEveryElementWithAssetIdsForReplacedOnes() {
        assertNull(canvas.brief(USER, PROJECT), "没有画布选择时不附加");
        canvas.bind(USER, PROJECT, "G1", new BindRequest("REPLACE", null, 6L, null));
        canvas.bind(USER, PROJECT, "S1", new BindRequest("REMOVE", null, null, null));
        Map<String, Object> brief = canvas.brief(USER, PROJECT);
        List<Map<String, Object>> items = (List<Map<String, Object>>) brief.get("elements");
        assertEquals(5, items.size());
        Map<String, Object> product = items.stream().filter(i -> "G1".equals(i.get("id"))).findFirst().orElseThrow();
        assertEquals("REPLACE", product.get("action"));
        assertEquals(List.of(100L), ((ElementCanvasService.Replacement) product.get("replacement")).assetIds());
        assertEquals("REMOVE", items.stream().filter(i -> "S1".equals(i.get("id"))).findFirst().orElseThrow().get("action"));
        assertEquals("KEEP", items.stream().filter(i -> "P1".equals(i.get("id"))).findFirst().orElseThrow().get("action"));
        ArgumentCaptor<ElementBindingRow> row = ArgumentCaptor.forClass(ElementBindingRow.class);
        verify(mapper, org.mockito.Mockito.atLeastOnce()).upsert(row.capture(), any());
        assertEquals(11L, row.getAllValues().get(0).analysisId(), "记录画布依据的分析版本");
    }

    @Test
    void creationWithoutPlanAcceptsAllSevenSettingsWithoutInventingAnalysis() {
        creationProject("SAME_STYLE", 20L);
        var view = canvas.view(USER, PROJECT);
        assertEquals("CREATION", view.source());
        assertNull(view.analysis()); assertNull(view.report()); assertNull(view.referenceId()); assertNull(view.planId());
        assertTrue(view.shots().isEmpty());
        assertEquals(List.of("CP1", "CG1", "CS1", "CB1", "CV1", "CM1", "CF1"),
                view.elements().stream().map(v -> v.element().id()).toList());
        assertTrue(view.elements().stream().allMatch(v -> v.element().shots().isEmpty()));
        canvas.bind(USER, PROJECT, "CP1", new BindRequest("REPLACE", null, 5L, null));
        canvas.bind(USER, PROJECT, "CB1", new BindRequest("REPLACE", null, null, "讲述晚归的故事"));
        canvas.bind(USER, PROJECT, "CM1", new BindRequest("REPLACE", 200L, null, null));
        assertTrue(saved.stream().allMatch(b -> b.analysisId() == null));
        assertEquals("CREATION", canvas.brief(USER, PROJECT).get("source"));
        assertNull(canvas.brief(USER, PROJECT).get("analysisId"));
        assertTrue(canvas.brief(USER, PROJECT).get("rule").toString().contains("整体要求"));
        var removed = canvas.bind(USER, PROJECT, "CB1", new BindRequest("REMOVE", null, null, null));
        assertEquals("REMOVE", removed.elements().stream().filter(item -> item.element().id().equals("CB1"))
                .findFirst().orElseThrow().action());
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "CP1", new BindRequest("REPLACE", 200L, null, null)));
        verify(analyses, never()).latest(anyLong(), anyLong());
    }

    @Test
    void referenceProjectWithoutSelectedReferenceAlsoUsesCreationSettings() {
        creationProject("REFERENCE", null);
        assertEquals("CREATION", canvas.view(USER, PROJECT).source());
        canvas.bind(USER, PROJECT, "CS1", new BindRequest("REPLACE", null, null, "雨后街道"));
        assertEquals("雨后街道", saved.getFirst().textValue());
        assertNull(saved.getFirst().analysisId());
    }

    @Test
    void creationTimelineUsesActualPlanShotsAndCumulativeDuration() {
        creationProject("SAME_STYLE", null);
        var plan = new PlanRow(50, PROJECT, 3, "DRAFT", "方案", null, "", null, null, null, null,
                "USER", false, Instant.EPOCH, null);
        var first = new ShotRow(61, 50, 1, 2500, "推开门", null, null, null, "TEXT_TO_VIDEO", "", null, false);
        var second = new ShotRow(62, 50, 2, 4000, "走进屋", null, null, null, "TEXT_TO_VIDEO", "", null, false);
        when(plans.latest(PROJECT)).thenReturn(plan);
        when(plans.detail(USER, 50)).thenReturn(new PlanService.PlanDetail(plan, List.of(first, second),
                Map.of(61L, List.of(200L, 100L))));
        when(assets.byIds(USER, List.of(200L, 100L))).thenReturn(List.of(new AssetListRow(100L, "IMAGE", "测试图", null,
                1L, null, "UPLOAD", 100L, "image/jpeg", 100, 100, null, Instant.EPOCH)));
        var view = canvas.view(USER, PROJECT);
        assertEquals(50L, view.planId()); assertEquals(3, view.planVersionNo()); assertEquals(6500L, view.durationMs());
        assertEquals(0, view.shots().getFirst().startSec()); assertEquals(2.5, view.shots().getFirst().endSec());
        assertEquals(2.5, view.shots().getLast().startSec()); assertEquals(6.5, view.shots().getLast().endSec());
        assertEquals("走进屋", view.shots().getLast().caption());
        assertEquals("/signed/1", view.shots().getFirst().previewUrl());
        assertNull(view.shots().getLast().previewUrl());
        assertTrue(view.elements().stream().allMatch(v -> v.element().shots().isEmpty()));
    }

    @Test
    void creationTimelinePrefersExplicitFirstFrameWithoutTreatingReferencesAsFirstFrame() {
        creationProject("SAME_STYLE",null);
        var plan=new PlanRow(50,PROJECT,1,"DRAFT","单视频",null,"",null,null,null,null,"USER",false,Instant.EPOCH,null);
        var shot=new ShotRow(61,50,1,5000,"转身",null,null,null,"IMAGE_TO_VIDEO","转身",null,false);
        var detail=new PlanService.PlanDetail(plan,List.of(shot),Map.of(61L,List.of(100L)),Map.of(61L,200L));
        when(plans.latest(PROJECT)).thenReturn(plan);when(plans.detail(USER,50)).thenReturn(detail);
        when(assets.byIds(USER,List.of(200L,100L))).thenReturn(List.of(
                new AssetListRow(200L,"IMAGE","首帧",null,2L,null,"UPLOAD",100L,"image/png",100,100,null,Instant.EPOCH),
                new AssetListRow(100L,"IMAGE","参考图",null,1L,null,"UPLOAD",100L,"image/png",100,100,null,Instant.EPOCH)));
        var storage=mock(StorageService.class);when(storage.signedUrl(2L)).thenReturn("/first-frame");
        when(storage.signedUrl(1L)).thenReturn("/reference");
        var source=new ElementCanvasSourceService(references,analyses,plans,assets,storage).load(USER,projects.get(USER,PROJECT));
        assertEquals("/first-frame",source.shots().getFirst().previewUrl());
        assertEquals(List.of(100L),detail.shotAssets().get(61L));assertEquals(200L,detail.firstFrameAssets().get(61L));
    }

    @Test
    void bindingsCannotLeakBetweenCreationAndReferenceOrElementTypes() {
        saved.add(new ElementBindingRow(PROJECT, "P1", 11L, "CHARACTER", "REPLACE", 100L, null, null, null));
        saved.add(new ElementBindingRow(PROJECT, "CP1", null, "CHARACTER", "REPLACE", 100L, null, null, null));
        saved.add(new ElementBindingRow(PROJECT, "CM1", null, "VOICE", "REPLACE", 200L, null, null, null));
        assertEquals(List.of("P1"), canvas.effectiveBindings(USER, PROJECT).stream().map(ElementBindingRow::elementId).toList());
        creationProject("SAME_STYLE", 20L);
        assertEquals(List.of("CP1"), canvas.effectiveBindings(USER, PROJECT).stream().map(ElementBindingRow::elementId).toList());
        assertEquals("KEEP", canvas.view(USER, PROJECT).elements().stream()
                .filter(e -> "CM1".equals(e.element().id())).findFirst().orElseThrow().action());
    }

    @Test
    void staleReferenceSettingsAreVisibleButCannotBeUsedForGenerationOrAudio() {
        saved.add(new ElementBindingRow(PROJECT, "M1", 10L, "MUSIC", "REPLACE", 200L, null, null, null));
        saved.add(new ElementBindingRow(PROJECT, "G1", 11L, "PRODUCT", "REPLACE", 100L, null, null, null));
        assertTrue(canvas.view(USER, PROJECT).elements().stream().filter(e -> "M1".equals(e.element().id())).findFirst().orElseThrow().stale());
        assertThrows(BusinessException.class, () -> canvas.brief(USER, PROJECT));
        assertEquals(List.of("G1"), canvas.effectiveBindings(USER, PROJECT).stream().map(ElementBindingRow::elementId).toList());
        canvas.bind(USER, PROJECT, "M1", new BindRequest("REPLACE", 200L, null, null));
        assertTrue(canvas.effectiveBindings(USER, PROJECT).stream().anyMatch(b -> "M1".equals(b.elementId())));
        assertEquals("REFERENCE", canvas.brief(USER, PROJECT).get("source"));
    }

    private void creationProject(String mode, Long referenceId) {
        when(projects.get(USER, PROJECT)).thenReturn(new ProjectRow(PROJECT, USER, null, mode, "NONE", "t", "DRAFT",
                referenceId, null, null, null, null, Instant.EPOCH, Instant.EPOCH));
    }

    private static AssetRow asset(long id, String type) {
        return new AssetRow(id, USER, type, "a" + id, null, 1L, null, "UPLOAD", null, Instant.EPOCH, Instant.EPOCH);
    }
}
