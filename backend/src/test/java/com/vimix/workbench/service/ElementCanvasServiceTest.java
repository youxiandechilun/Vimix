package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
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
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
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
    private ElementCanvasService canvas;
    private final List<ElementBindingRow> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        mapper = mock(ElementBindingMapper.class);
        ProjectService projects = mock(ProjectService.class);
        ReferenceService references = mock(ReferenceService.class);
        AnalysisService analyses = mock(AnalysisService.class);
        assets = mock(AssetService.class);
        profiles = mock(ProfileService.class);
        StorageService storage = mock(StorageService.class);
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
        when(analyses.latest(USER, 20L)).thenReturn(new AnalysisView(new AnalysisRow(11, 20, USER, 2, "PARTIAL", null, "s",
                "{}", null, null, false, false, Instant.EPOCH), new VideoAnalysisReport("c", List.of(), List.of(), null, null,
                List.of(), List.of(), elements, null)));
        when(assets.get(eq(USER), eq(100L))).thenReturn(asset(100, "IMAGE"));
        when(assets.get(eq(USER), eq(200L))).thenReturn(asset(200, "AUDIO"));
        when(profiles.get(USER, 5)).thenReturn(new ProfileDetail(new ProfileRow(5, USER, "PERSON", "出镜主播", null, null,
                Instant.EPOCH, Instant.EPOCH), List.of(new ProfileItemRow(5, 100, "正面", 1, "IMAGE", "正面", 1L))));
        when(profiles.get(USER, 6)).thenReturn(new ProfileDetail(new ProfileRow(6, USER, "PRODUCT", "护手霜", null, null,
                Instant.EPOCH, Instant.EPOCH), List.of(new ProfileItemRow(6, 100, "正面", 1, "IMAGE", "正面", 1L))));
        when(mapper.list(PROJECT)).thenAnswer(inv -> List.copyOf(saved));
        when(mapper.upsert(any(), any())).thenAnswer(inv -> {
            ElementBindingRow row = inv.getArgument(0);
            saved.removeIf(r -> r.elementId().equals(row.elementId()));
            saved.add(row);
            return 1;
        });
        canvas = new ElementCanvasService(mapper, projects, references, analyses, assets, profiles, storage,
                Clock.systemUTC());
    }

    @Test
    void characterAcceptsPersonProfileButNotProductProfile() {
        canvas.bind(USER, PROJECT, "P1", new BindRequest("REPLACE", null, 5L, null));
        assertEquals(5L, saved.get(0).profileId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> canvas.bind(USER, PROJECT, "P1", new BindRequest("REPLACE", null, 6L, null)));
        assertTrue(ex.getMessage().contains("人物资料"));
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
    void plotTakesTextAndCannotBeRemoved() {
        canvas.bind(USER, PROJECT, "B1", new BindRequest("REPLACE", null, null, "她洗完手涂护手霜"));
        assertEquals("她洗完手涂护手霜", saved.get(0).textValue());
        assertThrows(BusinessException.class, () -> canvas.bind(USER, PROJECT, "B1", new BindRequest("REMOVE", null, null, null)));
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

    private static AssetRow asset(long id, String type) {
        return new AssetRow(id, USER, type, "a" + id, null, 1L, null, "UPLOAD", null, Instant.EPOCH, Instant.EPOCH);
    }
}
