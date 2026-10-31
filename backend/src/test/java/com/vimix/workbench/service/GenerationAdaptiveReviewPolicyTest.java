package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;

/** Rework narrows only the authorization ceiling; model, effort and quality requirements remain unchanged. */
class GenerationAdaptiveReviewPolicyTest {
    final PlanMapper plans=mock(PlanMapper.class);final ProjectMapper projects=mock(ProjectMapper.class);
    final ModelCatalogService models=mock(ModelCatalogService.class);final AutomaticVideoRepairMapper repairs=mock(AutomaticVideoRepairMapper.class);
    final Instant now=Instant.parse("2026-10-29T00:00:00Z");final List<String> blockers=new ArrayList<>();
    final String original="{\"review\":{\"modelId\":9,\"priceVersionId\":4,\"unitBudgetMicro\":\"2000000\",\"reasoningEffort\":\"high\"}}";
    GenerationQualityPolicy policy;ModelRow model;PriceRow price;ProjectRow project;
    @BeforeEach void fixture(){
        policy=new GenerationQualityPolicy(plans,projects,models,2_000_000);ReflectionTestUtils.setField(policy,"repairs",repairs);
        var plan=mock(PlanRow.class);when(plan.projectId()).thenReturn(39L);when(plans.find(57)).thenReturn(Optional.of(plan));
        project=new ProjectRow(39,1,null,"REFERENCE","BOTH","测试","DRAFT",23L,null,null,9L,"high",now,now);when(projects.find(1,39)).thenReturn(Optional.of(project));
        model=new ModelRow(9,"model9","GPT-6.1 Sol","TEXT","openai-completions","provider",null,null,"gpt-6.1-sol",true,"high",262144,32768,"IMAGE",null,false,"v1",true,false,false,now,1L);
        price=new PriceRow(4,9,1,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,null,"已配置",now,true,now);
        when(models.resolve(1,Kind.TEXT,9L)).thenReturn(new ModelCatalogService.Resolved(model,price,"EXPLICIT"));
    }
    Root root(long user,long projectId,int number,String frozen){return new Root(132,user,projectId,56,"SMART",10_600_000,1_636_362,"SUBMITTING","canvas","audio",frozen,9,4,"high",number,null,now,now);}
    void adaptive(String context){
        when(repairs.byCorrectedPlan(57)).thenReturn(Optional.of(new Attempt(132,1,"SUBMITTING",140L,57L,null,null,context,null,now,now)));
        when(repairs.contextForCorrectedPlan(57)).thenReturn(context);when(repairs.find(132)).thenReturn(Optional.of(root(1,39,1,original)));
    }
    @Test void ordinaryGenerationRetainsTheOriginalTwoMillionPerShotCeiling(){
        var q=policy.quote(1,57,3,blockers);assertNotNull(q);assertTrue(blockers.isEmpty());assertEquals(2_000_000,q.unitBudgetMicro());assertEquals(6_000_000,q.maxMicro());
        assertEquals(9,q.modelId());assertEquals(4,q.priceVersionId());assertEquals("high",q.reasoningEffort());assertEquals(32768,model.maxOutputTokens());
        var legacy=new GenerationQualityPolicy(plans,projects,models,2_000_000);assertEquals(q,legacy.quote(1,57,3,new ArrayList<>()));
    }
    @Test void ownedFrozenOneMillionCeilingChangesOnlyBudgetAndFingerprintAndIsStableForExpectedReview(){
        var old=policy.quote(1,57,3,blockers);adaptive("{\"reviewUnitBudgetMicro\":1000000}");
        var q=policy.quote(1,57,3,blockers);assertNotNull(q);assertTrue(blockers.isEmpty());assertEquals(1_000_000,q.unitBudgetMicro());assertEquals(3_000_000,q.maxMicro());
        assertEquals(old.modelId(),q.modelId());assertEquals(old.priceVersionId(),q.priceVersionId());assertEquals(old.reasoningEffort(),q.reasoningEffort());assertEquals("high",q.reasoningEffort());assertEquals(32768,model.maxOutputTokens());
        assertNotEquals(old.fingerprint(),q.fingerprint());assertNotEquals(old,q);assertEquals(q,policy.quote(1,57,3,new ArrayList<>()));
    }
    @Test void onlyTheClosedIntervalBetweenOneMillionAndTheOriginalMaximumIsAccepted(){
        for(long cap:new long[]{1_000_000,1_500_000,2_000_000}){adaptive("{\"reviewUnitBudgetMicro\":"+cap+"}");var errors=new ArrayList<String>();var q=policy.quote(1,57,3,errors);assertNotNull(q,errors.toString());assertEquals(cap,q.unitBudgetMicro());}
        for(String cap:List.of("999999","2000001","0","-1","1.5","\"1000000\"","null","9223372036854775808")){
            adaptive("{\"reviewUnitBudgetMicro\":"+cap+"}");var errors=new ArrayList<String>();assertNull(policy.quote(1,57,3,errors),cap);assertFalse(errors.isEmpty(),cap);
        }
        adaptive("{}");assertNull(policy.quote(1,57,3,new ArrayList<>()));
    }
    @Test void arbitraryContextWithoutOwnedCurrentAttemptCannotAuthorizeAnAdaptiveBudget(){
        when(repairs.contextForCorrectedPlan(57)).thenReturn("{\"reviewUnitBudgetMicro\":1000000}");assertNull(policy.quote(1,57,3,new ArrayList<>()));
        adaptive("{\"reviewUnitBudgetMicro\":1000000}");when(repairs.find(132)).thenReturn(Optional.of(root(2,39,1,original)));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        when(repairs.find(132)).thenReturn(Optional.of(root(1,40,1,original)));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        when(repairs.find(132)).thenReturn(Optional.of(root(1,39,2,original)));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        adaptive("{\"reviewUnitBudgetMicro\":1000000}");when(repairs.contextForCorrectedPlan(57)).thenReturn("{\"reviewUnitBudgetMicro\":1500000}");assertNull(policy.quote(1,57,3,new ArrayList<>()));
    }
    @Test void changedModelPriceOrReasoningCannotBeHiddenBehindALowerAuthorization(){
        adaptive("{\"reviewUnitBudgetMicro\":1000000}");
        var changedPrice=new PriceRow(5,9,2,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,null,"新版价格",now,true,now);
        when(models.resolve(1,Kind.TEXT,9L)).thenReturn(new ModelCatalogService.Resolved(model,changedPrice,"EXPLICIT"));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        when(models.resolve(1,Kind.TEXT,9L)).thenReturn(new ModelCatalogService.Resolved(model,price,"EXPLICIT"));
        var different=new ProjectRow(39,1,null,"REFERENCE","BOTH","测试","DRAFT",23L,null,null,9L,"medium",now,now);when(projects.find(1,39)).thenReturn(Optional.of(different));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        when(projects.find(1,39)).thenReturn(Optional.of(project));when(repairs.find(132)).thenReturn(Optional.of(root(1,39,1,original.replace("\"modelId\":9","\"modelId\":10"))));assertNull(policy.quote(1,57,3,new ArrayList<>()));
    }
    @Test void theFrozenOriginalCeilingAndCurrentGlobalCeilingRemainHardBounds(){
        adaptive("{\"reviewUnitBudgetMicro\":1500000}");when(repairs.find(132)).thenReturn(Optional.of(root(1,39,1,original.replace("2000000","1000000"))));assertNull(policy.quote(1,57,3,new ArrayList<>()));
        adaptive("{\"reviewUnitBudgetMicro\":2000000}");var limited=new GenerationQualityPolicy(plans,projects,models,1_500_000);ReflectionTestUtils.setField(limited,"repairs",repairs);assertNull(limited.quote(1,57,3,new ArrayList<>()));
        var disabled=new GenerationQualityPolicy(plans,projects,models,0);ReflectionTestUtils.setField(disabled,"repairs",repairs);assertNull(disabled.quote(1,57,3,new ArrayList<>()));
    }
}
