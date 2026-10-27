package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentCreativeToolService;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.model.AudioModels.Timeline;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.CreativeStateMapper;
import com.vimix.workbench.mapper.ImageDesignMapper;
import com.vimix.workbench.model.ImageDesignModels.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** 真实MySQL迁移、映射、事务与归属；图片模型调用用工具边界验证，不产生付费请求。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnifiedCreativeStateMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path directory;
    private ImageDesignMapper designRows;
    private ImageDesignService designs;
    private AssetService assets;
    private StorageService storage;
    private CandidateMediaAccess media;
    private CreativeStateService state;

    @BeforeEach void creativeServices() {
        designRows = mapper(ImageDesignMapper.class);
        storage = mock(StorageService.class);
        assets = new AssetService(mapper(AssetMapper.class), storage, null, transaction(), clock);
        designs = proxy(new ImageDesignService(designRows, plans, projects, projectService, assets, json, clock), ImageDesignService.class);
        media = mock(CandidateMediaAccess.class);
        when(media.recovery(any())).thenReturn(new CandidateMediaAccess.Recovery(false, null));
        state = new CreativeStateService(projectService, projects, mapper(CreativeStateMapper.class), planService, media, designs, clock);
    }

    @Test void staticDesignDoesNotReplaceVideoPlanAndCannotSubmitVideoStage() {
        long owner = user(); var project = project(owner);
        long video = plan(project.id(), 1);
        var design = designs.saveFromAgent(owner, project.id(), "unused-unit", draft(List.of(), "1:1"), false, null);
        assertEquals("POSTER", plans.find(design.planVersionId()).orElseThrow().outputKind());
        assertEquals(video, planService.latest(project.id()).id());
        assertEquals(List.of(video), planService.versions(owner, project.id()).stream().map(PlanRow::id).toList());
        var planner = new GenerationPlanner(mock(ModelCatalogService.class), assets, mock(CreditAccountService.class),
                mock(ProfileService.class), mock(GenerationReviewService.class));
        var detail = planService.detail(owner, design.planVersionId());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class, () -> planner.quote(owner, detail,
                detail.shots(), null, null, "VIDEOS", Map.of())).code());
        var next = planService.save(owner, project.id(), new PlanService.PlanDraft("新视频", null, "文案", null, null,
                null, null, List.of(new PlanService.ShotDraft(3000, "画面", null, null, null, "TEXT_TO_IMAGE", "提示词", null, List.of()))),
                "USER", video, false);
        assertEquals(3, next.plan().versionNo());
        assertEquals("DRAFT", plans.find(design.planVersionId()).orElseThrow().status());
        assertEquals(1, designs.list(owner, project.id()).size());
        assertThrows(BusinessException.class, () -> designs.list(user(), project.id()));
    }

    @Test void inspectedImageDesignAndItsForkKeepUserChosenReferenceOrder() throws Exception {
        long owner=user(); var project=project(owner);
        long first=imageAsset(owner),second=imageAsset(owner),third=imageAsset(owner);
        List<Long> selected=List.of(third,first,second);
        String unitId=unit(owner,project.id());
        selected.forEach(asset->designRows.inspected(unitId,asset));
        var design=designs.saveFromAgent(owner,project.id(),unitId,draft(selected,"1:1"),false,null);
        var detail=planService.detail(owner,design.planVersionId());
        assertEquals(selected,detail.shotAssets().get(detail.shots().getFirst().id()));
        jdbc.update("UPDATE business_task SET status='SUCCEEDED' WHERE id=(SELECT task_id FROM agent_unit WHERE unit_id=?)",unitId);
        jdbc.update("UPDATE agent_unit SET status='SUCCEEDED',finished_at=UTC_TIMESTAMP(3) WHERE unit_id=?",unitId);
        var fork=service.fork(owner,project.id(),key());
        var copied=plans.allVersions(fork.id()).getFirst();
        var copiedDetail=planService.detail(owner,copied.id());
        assertEquals(selected,copiedDetail.shotAssets().get(copiedDetail.shots().getFirst().id()));
    }

    @Test void realImageInspectionMustPrecedeImageDesignAndCannotReadUnselectedOrForeignImage() throws Exception {
        long owner = user(); var project = project(owner);
        long asset = imageAsset(owner), foreign = imageAsset(user());
        projects.addSelection(project.id(), "ASSET", asset, clock.instant());
        String unitId = unit(owner, project.id());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class, () ->
                designs.saveFromAgent(owner, project.id(), unitId, draft(List.of(asset), "9:16"), false, null)).code());
        assertTrue(designs.list(owner, project.id()).isEmpty());
        var references = new CreativeReferenceService(projectService, planService, assets, mock(ProfileService.class),
                storage, tasks, media, mock(CandidateFeedbackContextService.class), json, mock(ProjectCanvasElementStore.class));
        var catalog = mock(ModelCatalogService.class); var model = mock(ModelRow.class);
        when(model.acceptsImages()).thenReturn(true); when(catalog.model(99)).thenReturn(model);
        var tools = new AgentCreativeToolService(references, mock(ElementCanvasMutationService.class), designs, designRows, tasks, catalog, json,
                mock(ProjectCanvasElementService.class));
        var unit = tasks.unit(unitId).orElseThrow();
        var result = tools.handle(unit, "vimix_asset_inspect", json.readTree("{\"assetIds\":[" + asset + "]}"));
        assertFalse(result.isError()); assertEquals("image", result.content().get(1).type());
        assertFalse(result.content().get(1).data().isBlank());
        assertEquals(List.of(asset), designRows.inspectedAssets(unitId));
        assertThrows(BusinessException.class, () -> tools.handle(unit, "vimix_asset_inspect", json.readTree("{\"assetIds\":[" + foreign + "]}")));
        var design = designs.saveFromAgent(owner, project.id(), unitId, draft(List.of(asset), "9:16"), false, null);
        var detail = planService.detail(owner, design.planVersionId());
        assertEquals(List.of(asset), detail.shotAssets().get(detail.shots().getFirst().id()));
        assertTrue(detail.shots().getFirst().prompt().contains("9:16"));
        assertEquals("IMAGE_EDIT", detail.shots().getFirst().generationMethod());
        assertEquals("标签文字不清晰", design.uncertainties().getFirst());
    }

    @Test void editCreatesNewVersionAndConcurrentOldEditRollsBackWithoutReplacingVideoPlan() {
        long owner = user(); var project = project(owner); long video = plan(project.id(), 1);
        var original = designs.saveFromAgent(owner, project.id(), "unused", draft(List.of(), "1:1"), false, null);
        var edited = designs.edit(owner, original.id(), edit(original.planVersionId()));
        assertNotEquals(original.planVersionId(), edited.planVersionId());
        assertEquals("16:9", edited.aspectRatio());
        long before = count("plan_version", project.id());
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class, () -> designs.edit(owner,
                original.id(), edit(original.planVersionId()))).code());
        assertEquals(before, count("plan_version", project.id()));
        assertEquals(2, designs.list(owner, project.id()).size());
        assertEquals(video, planService.latest(project.id()).id());
        assertThrows(BusinessException.class, () -> designs.edit(user(), edited.id(), edit(edited.planVersionId())));
    }

    @Test void canvasReadsRealCopyCandidateStatusesAndStableShotAssociations() {
        long owner = user(); var project = project(owner); long planId = plan(project.id(), 1);
        long shot = plans.shots(planId).getFirst().id();
        message(project.id(), "TEXT", "这是一段可复用宣传文案", null);
        long task = task(owner, project.id(), "GENERATE", "FAILED");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?", planId, task);
        GeneratedId step = new GeneratedId(); tasks.insertStep(step, task, 1, "IMAGE", shot, null);
        GeneratedId candidate = new GeneratedId(); Instant now = clock.instant();
        tasks.insertCandidate(candidate, new CandidateRow(0, owner, project.id(), task, step.value(), 1, "IMAGE", "商品宣传图",
                null, null, "DISCARDED", false, false, now, now.plusSeconds(3600)));
        when(media.recovery(any())).thenReturn(new CandidateMediaAccess.Recovery(true, null));
        var snapshot = state.get(owner, project.id());
        assertEquals(planId, snapshot.latestPlan().plan().id());
        assertEquals("这是一段可复用宣传文案", snapshot.copyBlocks().getFirst().text());
        var output = snapshot.candidates().getFirst();
        assertEquals(candidate.value(), output.candidateId()); assertEquals("DISCARDED", output.status());
        assertEquals("FAILED", output.taskStatus()); assertEquals(shot, output.shotId()); assertTrue(output.canRestore());
        assertNull(output.previewUrl());
        assertThrows(BusinessException.class, () -> state.get(user(), project.id()));
    }

    @Test void guardedCanvasWriteRejectsStaleRevisionAndForeignProject() {
        long owner = user(); var project = project(owner);
        var sources = new ElementCanvasSourceService(mock(ReferenceService.class), mock(AnalysisService.class), planService, assets, storage);
        var canvas = proxy(new ElementCanvasService(elementBindings, projectService, mock(ReferenceService.class), sources,
                assets, mock(ProfileService.class), storage, clock, state), ElementCanvasService.class);
        var changes = proxy(new ElementCanvasMutationService(projects, canvas), ElementCanvasMutationService.class);
        String revision = canvas.view(owner, project.id()).revision();
        changes.apply(owner, project.id(), new ElementCanvasMutationService.Command(revision, "CG1", "REPLACE", null, null, "红色包装"));
        assertEquals("红色包装", elementBindings.list(project.id()).getFirst().textValue());
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class, () -> changes.apply(owner,
                project.id(), new ElementCanvasMutationService.Command(revision, "CG1", "REPLACE", null, null, "旧修改"))).code());
        assertThrows(BusinessException.class, () -> changes.apply(user(), project.id(),
                new ElementCanvasMutationService.Command(canvas.revision(owner, project.id()), "CG1", "KEEP", null, null, null)));
        assertEquals("红色包装", elementBindings.list(project.id()).getFirst().textValue());
    }

    @Test void forkPreservesStaticOutputKindAndCopiesDesignWithoutCopyingCandidates() {
        long owner = user(); var project = project(owner);
        var original = designs.saveFromAgent(owner, project.id(), "unused", draft(List.of(), "1:1"), false, null);
        designs.edit(owner, original.id(), edit(original.planVersionId()));
        message(project.id(), "PLAN", "图片设计", json.writeValueAsString(new ChatService.PlanCard(original.planVersionId())));
        var fork = service.fork(owner, project.id(), UUID.randomUUID().toString());
        var copied = designs.list(owner, fork.id());
        assertEquals(2, copied.size());
        var copy = copied.getFirst();
        assertNotEquals(original.planVersionId(), copy.planVersionId());
        assertEquals("POSTER", plans.find(copy.planVersionId()).orElseThrow().outputKind());
        assertNull(planService.latest(fork.id()));
        var oldCopy = copied.getLast();
        assertEquals("SUPERSEDED", plans.find(oldCopy.planVersionId()).orElseThrow().status());
        assertFalse(plans.currentImageDesign(oldCopy.planVersionId()));
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class,
                () -> planService.confirm(owner, oldCopy.planVersionId())).code());
        assertEquals(0, count("candidate", fork.id()));
        projectService.delete(owner, fork.id());
        assertEquals(0, count("image_design", fork.id()));
        assertEquals(2, designs.list(owner, project.id()).size());
    }

    @Test void oldStaticDesignTargetsAreRejectedBeforeReadingMediaOrAuthorizingATurn() {
        long owner = user(); var project = project(owner);
        var original = designs.saveFromAgent(owner, project.id(), "unused", draft(List.of(), "1:1"), false, null);
        designs.edit(owner, original.id(), edit(original.planVersionId()));
        long shot = plans.shots(original.planVersionId()).getFirst().id();
        long task = task(owner, project.id(), "GENERATE", "SUCCEEDED");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?", original.planVersionId(), task);
        var step = new GeneratedId(); tasks.insertStep(step, task, 1, "IMAGE", shot, null);
        var candidate = new GeneratedId(); var now = clock.instant();
        tasks.insertCandidate(candidate, new CandidateRow(0, owner, project.id(), task, step.value(), 1, "IMAGE", "旧海报", null,
                null, "AVAILABLE", false, false, now, now.plusSeconds(3600)));
        var feedback = new CandidateFeedbackContextService(tasks, planService, media, storage, json);
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class,
                () -> feedback.prepare(owner, project.id(), candidate.value(), true)).code());
        var references = new CreativeReferenceService(projectService, planService, assets, mock(ProfileService.class), storage,
                tasks, media, feedback, json, mock(ProjectCanvasElementStore.class));
        assertEquals(ErrorCode.VERSION_CONFLICT, assertThrows(BusinessException.class, () -> references.prepare(owner,
                project.id(), List.of(new CreativeReferenceService.Reference("SHOT", shot)), true)).code());
        var review = new GenerationReviewService(mapper(com.vimix.workbench.mapper.GenerationReviewMapper.class), tasks, planService, media, clock);
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> review.select(owner, candidate.value(), true)).code());
        verify(media, never()).resolve(anyLong(), anyLong());
    }

    @Test void submittedImageStepKeepsItsOwnDesignAspectRatioAfterANewDesignVersion() {
        long owner = user(); var project = project(owner);
        var original = designs.saveFromAgent(owner, project.id(), "unused", draft(List.of(), "1:1"), false, null);
        long shot = plans.shots(original.planVersionId()).getFirst().id();
        long task = task(owner, project.id(), "GENERATE", "SUCCEEDED");
        var step = new GeneratedId(); tasks.insertStep(step, task, 1, "IMAGE", shot, null);
        assertEquals("1:1", generationInputs.designAspectRatio(step.value()).orElseThrow());
        designs.edit(owner, original.id(), edit(original.planVersionId()));
        var model = mock(ModelRow.class); when(model.id()).thenReturn(99L);
        var input = new GenerationInputService(generationInputs, assets, storage, media, json, clock).input(owner,
                new com.vimix.workbench.mapper.GenerationInputMapper.InputRow(step.value(), "IMAGES", 99, "画面", 1000, 1,
                        null, null, null, "[]", clock.instant()), model, com.vimix.workbench.service.media.MediaAdapter.Kind.IMAGE, directory);
        assertEquals("1:1", input.aspectRatio());
    }

    @Test void completedBusinessConversationIsBoundedAndCurrentUserMessageIsExcluded() {
        long owner = user(); var project = project(owner);
        for (int i = 0; i < 14; i++) {
            projects.insertMessage(new GeneratedId(), project.id(), i % 2 == 0 ? "USER" : "AGENT", "TEXT",
                    "历史正文".repeat(2000), null, "history-" + i, "DONE", clock.instant());
        }
        projects.insertMessage(new GeneratedId(), project.id(), "USER", "TEXT", "当前请求不要重复", null,
                "current-request", "DONE", clock.instant());
        projects.insertMessage(new GeneratedId(), project.id(), "AGENT", "TEXT", "失败内容不进入历史", null,
                null, "FAILED", clock.instant());
        var brief = mock(ProjectBriefService.class);
        var briefValue = json.readValue("{\"projectId\":" + project.id() + ",\"selectedAnalysesTruncated\":false}", ProjectBriefService.Brief.class);
        when(brief.brief(owner, project.id())).thenReturn(briefValue);
        var audio = mock(AudioTimelineService.class); when(audio.get(owner, project.id())).thenReturn(new Timeline(0, 1, List.of()));
        var canvas = new ElementCanvasService(elementBindings, projectService, mock(ReferenceService.class),
                new ElementCanvasSourceService(mock(ReferenceService.class), mock(AnalysisService.class), planService, assets, storage),
                assets, mock(ProfileService.class), storage, clock, state);
        var context = new ProjectAgentContextService(brief, planService, canvas, audio, mapper(CreativeStateMapper.class), json)
                .context(owner, project.id(), "current-request");
        var history = context.path("conversation");
        assertTrue(history.path("truncated").asBoolean());
        assertEquals(24_000, history.path("characterCount").asInt());
        assertTrue(history.path("turns").size() <= 12);
        assertFalse(json.writeValueAsString(history).contains("当前请求不要重复"));
        assertFalse(json.writeValueAsString(history).contains("失败内容不进入历史"));
        assertTrue(context.path("canvas").path("creativeState").path("copyBlocksTruncated").asBoolean());
        var page = state.history(owner, project.id(), "COPY", 2, 5);
        assertEquals(7, page.total()); assertEquals(2, page.copyBlocks().size());
    }

    private Draft draft(List<Long> sources, String ratio) {
        return new Draft("POSTER", "商品海报", sources, sources.isEmpty() ? List.of() : List.of("红色盒装商品"),
                List.of("红", "白"), "商品居中，标题在上方", List.of(), List.of("标签文字不清晰"), "新品上市", "用户确认的文案",
                "简洁商品宣传图，保留真实包装", ratio);
    }

    private EditRequest edit(long expected) {
        return new EditRequest("新标题", List.of(), List.of(), List.of("白"), "商品靠左，文案靠右", List.of(), List.of(),
                "新的标题", "文案", "留白", "16:9", expected);
    }

    private long imageAsset(long owner) throws Exception {
        Path file = directory.resolve(UUID.randomUUID() + ".png");
        byte[] bytes = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5eUAAAAASUVORK5CYII=");
        Files.write(file, bytes);
        jdbc.update("INSERT INTO storage_object(owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,created_at)"
                + " VALUES(?,'PERSISTENT',?,?,'image/png',?,UTC_TIMESTAMP(3))", owner, UUID.randomUUID().toString(), bytes.length, "persistent/" + owner + "/" + file.getFileName());
        long objectId = jdbc.queryForObject("SELECT MAX(id) FROM storage_object WHERE owner_user_id=?", Long.class, owner);
        var object = new ObjectRow(objectId, owner, "PERSISTENT", "hash", bytes.length, "image/png", "persistent/" + owner + "/test.png", 1, 1, null, clock.instant());
        when(storage.object(objectId)).thenReturn(object); when(storage.path(object)).thenReturn(file);
        jdbc.update("INSERT INTO asset(user_id,asset_type,name,object_id,source,created_at,updated_at) VALUES(?,'IMAGE','参考商品',?,'UPLOAD',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", owner, objectId);
        return jdbc.queryForObject("SELECT MAX(id) FROM asset WHERE user_id=?", Long.class, owner);
    }

    private String unit(long owner, long projectId) {
        long task = task(owner, projectId, "CHAT", "RUNNING");
        jdbc.update("UPDATE business_task SET model_config_id=99 WHERE id=?", task);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,created_at)"
                + " VALUES(?,?,?,?,'CHAT',?,'RUNNING',UTC_TIMESTAMP(3))", id, owner, task, projectId, "a".repeat(64));
        return id;
    }
}
