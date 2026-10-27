package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.service.AnalysisService;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectCanvasElementMapper;
import com.vimix.workbench.model.CreativeStateModels.State;
import com.vimix.workbench.service.ElementCanvasService.BindRequest;
import com.vimix.workbench.service.PlanService.PlanDraft;
import com.vimix.workbench.service.PlanService.ShotDraft;
import com.vimix.workbench.service.ProjectCanvasElementService.ElementDraft;
import com.vimix.workbench.service.ProjectCanvasElementService.SaveRequest;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 真迁移、映射和事务，所有资料仅写随机私库；模型与文件预览不产生外部请求。 */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectCanvasElementsMysqlTest extends ProjectConversationMysqlFixture {
    private AssetService assets;
    private AssetMapper assetRows;
    private StorageService storage;
    private ElementCanvasService canvas;
    private ProjectCanvasElementService elements;
    private ProjectCanvasElementStore store;
    private ProjectCanvasElementMapper rows;

    @BeforeEach void services() {
        assetRows=mapper(AssetMapper.class); rows=mapper(ProjectCanvasElementMapper.class);
        storage=mock(StorageService.class);
        when(storage.signedUrl(any(Long.class))).thenAnswer(call -> "/preview/"+call.getArgument(0));
        assets=new AssetService(assetRows,storage,null,transaction(),clock);
        var profiles=new ProfileService(assetRows,assets,clock,projects);
        planService=proxy(new PlanService(plans,projectService,assets,clock,projects),PlanService.class);
        store=new ProjectCanvasElementStore(rows,projects,elementBindings,assets,profiles,storage,planService,json);
        var sources=new ElementCanvasSourceService(mock(ReferenceService.class),mock(AnalysisService.class),planService,assets,storage,store);
        var state=mock(CreativeStateService.class);
        when(state.get(anyLong(),anyLong())).thenReturn(new State(null,List.of(),List.of(),List.of(),false,false,false));
        canvas=proxy(new ElementCanvasService(elementBindings,projectService,mock(ReferenceService.class),sources,assets,profiles,storage,clock,state),ElementCanvasService.class);
        elements=proxy(new ProjectCanvasElementService(projects,rows,store,elementBindings,canvas,planService,assets,json,clock),ProjectCanvasElementService.class);
    }

    @Test void planReferencedImagesRemainVisibleWithoutSelectionsAndTwoAnglesStayOneCharacter() {
        long user=user(), project=project(user).id();
        long a=asset(user,"IMAGE","场景文件名也不能决定类别"), b=asset(user,"IMAGE","同一人物的另一角度"), c=asset(user,"IMAGE","另一个人物");
        var plan=planService.save(user,project,draft(List.of(a,b),List.of(c)),"USER",null,false);
        assertTrue(projects.selections(project).isEmpty());
        var initial=canvas.view(user,project);
        assertTrue(initial.elements().isEmpty()); assertEquals(3,initial.selectedMaterials().size());
        assertTrue(initial.selectedMaterials().stream().noneMatch(m -> m.classified()));
        var saved=elements.save(user,project,new SaveRequest(initial.revision(),List.of(
                entity(null,"CHARACTER","人物甲",List.of(a,b),List.of(1)),
                entity(null,"CHARACTER","人物乙",List.of(c),List.of(2)),
                entity(null,"SCENE","工作室",List.of(),List.of(1)),
                entity(null,"SCENE","展厅",List.of(),List.of(2)))),"AGENT");
        assertEquals(4,saved.elements().size());
        assertEquals(2,saved.elements().stream().filter(e -> e.element().type().equals("CHARACTER")).count());
        var first=saved.elements().stream().filter(e -> e.element().name().equals("人物甲")).findFirst().orElseThrow();
        assertEquals(List.of(a,b),first.assets().stream().map(v -> v.id()).toList());
        assertEquals(plan.plan().id(),first.planVersionId()); assertEquals(List.of(plan.shots().getFirst().id()),first.shotIds());
        assertTrue(saved.elements().stream().filter(e -> e.element().type().equals("SCENE")).allMatch(e -> e.assets().isEmpty()));
        assertTrue(saved.selectedMaterials().stream().allMatch(m -> m.classified()));
        assertNotNull(canvas.brief(saved)); assertTrue(canvas.brief(saved).get("rule").toString().contains("同一元素多张素材"));
        assertEquals(0,count("business_task",project));
    }

    @Test void profileAnglesAndTextSourcesAreVisibleAndUserCanExplicitlyChooseOwnedLibraryAssets() {
        long user=user(), project=project(user).id(), a=asset(user,"IMAGE","正面"), b=asset(user,"IMAGE","侧面"), text=asset(user,"TEXT","故事说明");
        var profile=new GeneratedId(); assetRows.insertProfile(profile,user,"PERSON","同一人物",null,null,clock.instant());
        assetRows.insertProfileItem(profile.value(),a,"正面",0); assetRows.insertProfileItem(profile.value(),b,"侧面",1);
        projectService.select(user,project,"PROFILE",profile.value(),true); projectService.select(user,project,"ASSET",text,true);
        var initial=canvas.view(user,project);
        assertEquals(2,initial.selectedMaterials().size());
        assertEquals(List.of(a,b),initial.selectedMaterials().stream().filter(m -> m.kind().equals("PROFILE")).findFirst().orElseThrow().assetIds());
        assertNull(initial.selectedMaterials().stream().filter(m -> m.id()==text && m.kind().equals("ASSET")).findFirst().orElseThrow().previewUrl());
        var saved=elements.save(user,project,new SaveRequest(initial.revision(),List.of(entity(null,"CHARACTER","角色",List.of(a,b),List.of()),
                entity(null,"PLOT","故事",List.of(text),List.of()))),"AGENT");
        assertEquals(2,saved.elements().size());
        long personal=asset(user,"IMAGE","用户亲自选的新图");
        assertThrows(BusinessException.class,() -> elements.save(user,project,new SaveRequest(saved.revision(),List.of(
                entity(null,"SCENE","不能猜库内图",List.of(personal),List.of()))),"AGENT"));
        assertEquals(3,elements.save(user,project,new SaveRequest(saved.revision(),List.of(
                entity(null,"SCENE","用户主动选图",List.of(personal),List.of()))),"USER").elements().size());
        verify(storage,never()).signedUrl((Long)null);
    }

    @Test void explicitFirstFrameAndAuxiliaryReferencesRemainVisibleAsSeparateMaterials() {
        long user=user(),project=project(user).id(),first=asset(user,"IMAGE","首帧"),reference=asset(user,"IMAGE","辅助参考");
        var draft=new PlanDraft("单视频",null,"转身",null,null,null,null,List.of(
                new ShotDraft(5000,"转身",null,null,null,"IMAGE_TO_VIDEO","转身",null,List.of(reference),null,first)));
        // 元素画布读取工作台方案；工坊方案按既有隔离规则不进入工作台 latest。
        var plan=planService.save(user,project,draft,"USER",null,false);
        assertTrue(projects.selections(project).isEmpty());
        var view=canvas.view(user,project);
        assertEquals(List.of(first,reference),view.selectedMaterials().stream().map(material->material.id()).toList());
        assertEquals(List.of(reference),plan.shotAssets().get(plan.shots().getFirst().id()));
        assertEquals(first,plan.firstFrameAssets().get(plan.shots().getFirst().id()));
    }

    @Test void revisionProtectsUserChangesAndManualUpdateKeepsIdAndOtherElements() {
        long user=user(), project=project(user).id();
        var first=elements.save(user,project,request(user,project,List.of(entity(null,"CHARACTER","甲",List.of(),List.of()),
                entity(null,"CHARACTER","乙",List.of(),List.of()))),"AGENT");
        String id=first.elements().stream().filter(e -> e.element().name().equals("甲")).findFirst().orElseThrow().element().id();
        canvas.bind(user,project,id,new BindRequest("REPLACE",null,null,"用户选择的外观",first.revision()));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,() -> elements.save(user,project,
                new SaveRequest(first.revision(),List.of(entity(id,"CHARACTER","甲",List.of(),List.of()))),"AGENT")).code());
        var model=elements.save(user,project,request(user,project,List.of(entity(id,"CHARACTER","甲",List.of(),List.of()))),"AGENT");
        assertEquals("用户选择的外观",model.elements().stream().filter(e -> e.element().id().equals(id)).findFirst().orElseThrow().replacement().text());
        var manual=elements.save(user,project,new SaveRequest(model.revision(),List.of(new ElementDraft(id,"CHARACTER","甲的新名字","用户改描述",List.of(),List.of()))),"USER");
        assertEquals(2,manual.elements().size());
        var changed=manual.elements().stream().filter(e -> e.element().id().equals(id)).findFirst().orElseThrow();
        assertEquals("USER",changed.origin()); assertEquals("用户改描述",changed.element().description()); assertNull(changed.replacement());
        assertEquals("甲的新名字",changed.element().name()); assertTrue(elementBindings.list(project).isEmpty());
    }

    @Test void newPlanAndElementsCommitAtomicallyAndOldShotLinksNeverAttachToNewVersion() {
        long user=user(), project=project(user).id(), image=asset(user,"IMAGE","资料图");
        projectService.select(user,project,"ASSET",image,true);
        String before=canvas.revision(user,project);
        assertThrows(BusinessException.class,() -> elements.savePlanAndElements(user,project,draft(List.of(image),List.of()),"AGENT",null,false,null,
                new SaveRequest(before,List.of(entity(null,"CHARACTER","人物",List.of(image),List.of(3))))));
        assertTrue(plans.versions(project).isEmpty()); assertTrue(rows.list(project).isEmpty());
        var saved=elements.savePlanAndElements(user,project,draft(List.of(image),List.of()),"AGENT",null,false,null,
                new SaveRequest(before,List.of(entity(null,"CHARACTER","人物",List.of(image),List.of(2)))));
        var entity=canvas.view(user,project).elements().getFirst();
        assertEquals(List.of(saved.shots().get(1).id()),entity.shotIds());
        var later=planService.save(user,project,draft(List.of(),List.of()),"USER",saved.plan().id(),false);
        var after=canvas.view(user,project).elements().getFirst();
        assertEquals(saved.plan().id(),after.planVersionId()); assertTrue(after.element().shots().isEmpty()); assertTrue(after.shotIds().isEmpty());
        assertEquals(entity.element().id(),after.element().id()); assertEquals(later.plan().id(),canvas.view(user,project).planId());
        assertThrows(BusinessException.class,() -> elements.savePlanAndElements(user,project,draft(List.of(),List.of()),"AGENT",saved.plan().id(),false,
                saved.plan().id(),request(user,project,List.of(entity(after.element().id(),"CHARACTER","人物",List.of(image),List.of(1))))));
        assertEquals(2,plans.versions(project).size());
    }

    @Test void ownershipDuplicatesTypesAndMissingAssetsCannotPartiallyWrite() {
        long user=user(), foreign=user(), project=project(user).id(), foreignImage=asset(foreign,"IMAGE","其他用户资料");
        var request=request(user,project,List.of(entity(null,"CHARACTER","甲",List.of(),List.of()),entity(null,"CHARACTER","甲",List.of(),List.of())));
        assertEquals(ErrorCode.BAD_REQUEST,assertThrows(BusinessException.class,() -> elements.save(user,project,request,"AGENT")).code());
        assertTrue(rows.list(project).isEmpty());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,() -> elements.save(foreign,project,request,"USER")).code());
        assertThrows(BusinessException.class,() -> elements.save(user,project,request(user,project,List.of(entity(null,"CHARACTER","越权",List.of(foreignImage),List.of()))),"USER"));
        var saved=elements.save(user,project,request(user,project,List.of(entity(null,"CHARACTER","甲",List.of(),List.of()))),"AGENT");
        assertThrows(BusinessException.class,() -> elements.save(user,project,new SaveRequest(saved.revision(),List.of(entity(null,"CHARACTER","甲",List.of(),List.of()))),"AGENT"));
        String id=saved.elements().getFirst().element().id();
        assertThrows(BusinessException.class,() -> elements.save(user,project,new SaveRequest(saved.revision(),List.of(entity(id,"SCENE","甲",List.of(),List.of()))),"USER"));
        assertEquals(1,rows.list(project).size());
    }

    @Test void legacySettingsRemainEditableAndReferenceModeCannotCreateModelElements() {
        long user=user(), project=project(user).id();
        assertTrue(canvas.view(user,project).elements().isEmpty());
        canvas.bind(user,project,"CP1",new BindRequest("REPLACE",null,null,"原先手动人物"));
        assertEquals("CP1",canvas.view(user,project).elements().getFirst().element().id());
        var saved=elements.save(user,project,request(user,project,List.of(entity(null,"CHARACTER","第二个人物",List.of(),List.of()))),"AGENT");
        assertEquals(2,saved.elements().size()); assertEquals("原先手动人物",elementBindings.list(project).getFirst().textValue());
        jdbc.update("UPDATE project SET mode='REFERENCE' WHERE id=?",project);
        assertEquals(ErrorCode.BAD_REQUEST,assertThrows(BusinessException.class,() -> elements.save(user,project,new SaveRequest(saved.revision(),List.of()),"AGENT")).code());
    }

    @Test void audioEntityFeedsExistingComposeBindingAndDeletionShowsMissingSourceInsteadOfLosingTheElement() {
        long user=user(), project=project(user).id(), audio=asset(user,"AUDIO","口播"), image=asset(user,"IMAGE","人物图");
        var saved=elements.save(user,project,request(user,project,List.of(entity(null,"VOICE","口播",List.of(audio),List.of()),
                entity(null,"CHARACTER","人物",List.of(image),List.of()))),"USER");
        assertEquals(audio,canvas.effectiveBindings(user,project).getFirst().assetId());
        assertTrue(assets.references(user,image).stream().anyMatch(r -> r.label().contains("人物")));
        assetRows.delete(user,image);
        var missing=canvas.view(user,project).elements().stream().filter(e -> e.element().name().equals("人物")).findFirst().orElseThrow();
        assertEquals(saved.elements().stream().filter(e -> e.element().name().equals("人物")).findFirst().orElseThrow().element().id(),missing.element().id());
        assertEquals("（素材已删除）",missing.assets().getFirst().name()); assertNull(missing.assets().getFirst().previewUrl());
    }

    @Test void serializedWritesRecheckRevisionAfterAnotherUserEditCommits() throws Exception {
        long user=user(), project=project(user).id(); String revision=canvas.revision(user,project);
        var written=new CountDownLatch(1); var release=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(() -> transaction().executeWithoutResult(status -> {
                elements.save(user,project,new SaveRequest(revision,List.of(entity(null,"SCENE","用户场景",List.of(),List.of()))),"USER");
                written.countDown(); try { assertTrue(release.await(5,TimeUnit.SECONDS)); } catch(InterruptedException e) { throw new RuntimeException(e); }
            }));
            assertTrue(written.await(5,TimeUnit.SECONDS));
            var second=pool.submit(() -> assertThrows(BusinessException.class,() -> elements.save(user,project,new SaveRequest(revision,
                    List.of(entity(null,"SCENE","模型旧场景",List.of(),List.of()))),"AGENT")).code());
            try { assertThrows(TimeoutException.class,() -> second.get(150,TimeUnit.MILLISECONDS)); } finally { release.countDown(); }
            first.get(5,TimeUnit.SECONDS); assertEquals(ErrorCode.VERSION_CONFLICT,second.get(5,TimeUnit.SECONDS));
        }
        assertEquals(List.of("用户场景"),rows.list(project).stream().map(r -> r.name()).toList());
    }

    private SaveRequest request(long user,long project,List<ElementDraft> drafts) { return new SaveRequest(canvas.revision(user,project),drafts); }
    private ElementDraft entity(String id,String type,String name,List<Long> assets,List<Integer> shots) {
        return new ElementDraft(id,type,name,"已核实的"+name+"描述",assets,shots);
    }
    private PlanDraft draft(List<Long> first,List<Long> second) {
        return new PlanDraft("测试分镜",null,"文案",null,null,null,null,List.of(
                new ShotDraft(3000,"第一镜",null,null,null,"TEXT_TO_IMAGE","提示词",null,first),
                new ShotDraft(3000,"第二镜",null,null,null,"TEXT_TO_IMAGE","提示词",null,second)));
    }
    private long asset(long owner,String type,String name) {
        var key=new GeneratedId(); var now=clock.instant();
        assetRows.insert(key,new AssetRow(0,owner,type,name,null,null,"TEXT".equals(type)?"真实文字":null,"UPLOAD",null,now,now),now);
        return key.value();
    }
}
