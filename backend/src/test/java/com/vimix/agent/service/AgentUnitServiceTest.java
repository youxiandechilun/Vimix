package com.vimix.agent.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitRequest;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.SecretResolver.TextCredentials;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.model.SdkBillingModels.UnitRouteRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.ChatStreamService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.json.JsonMapper;

/** Captures the actual host boundary without starting an agent, network request or paid run. */
class AgentUnitServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-27T00:00:00Z");
    private static final String SYSTEM = " \n原客户端 system：人物、场景、物品。\n严格保持原文！\t ";
    private static final String CONTENT = "\n {\"script\":\"林夏：你好。\\n陈舟：请坐。\"} \n";

    private static final class Fixture {
        final AgentHostClient host = mock(AgentHostClient.class);
        final TaskMapper tasks = mock(TaskMapper.class);
        final BillingService billing = mock(BillingService.class);
        final SecretResolver secrets = mock(SecretResolver.class);
        final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        final TaskRow task = new TaskRow(42, 7, 4L, null, "STUDIO", "RUNNING", "original_assets_001", null, null,
                null, 10L, 20L, 0, 1, null, null, null, null, false, NOW, NOW);
        final ModelRow model;
        final AgentUnitService service;
        Fixture(int configuredLimit, boolean dev) {
            model = new ModelRow(10, "original-text", "真实文字模型", "TEXT", "openai-responses", "provider",
                    "https://catalog.invalid/v1", "OLD_ENV", "upstream-exact-model", true, "low,high", 128000,
                    configuredLimit, "text,image", null, true, "v1", true, false, dev, NOW, 9L);
            when(secrets.forTextModel(model)).thenReturn(new TextCredentials("https://frozen.invalid/v1", null, "test-only-key"));
            when(host.devSimulatorBaseUrl()).thenReturn("http://127.0.0.1:19999/dev");
            when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
            when(tasks.lockTask(42)).thenReturn(Optional.of(task));
            when(tasks.find(42)).thenReturn(Optional.of(task));
            service = new AgentUnitService(host, tasks, billing, List.of(), Clock.fixed(NOW, ZoneOffset.UTC), secrets,
                    transactions, mock(ChatStreamService.class));
        }
        AgentUnitService.StartRequest exact(Integer outputLimit) {
            return new AgentUnitService.StartRequest(7, task, 4L, "STUDIO", null, null, null, model, "high", SYSTEM,
                    CONTENT, List.of(new UnitImage("参考图", "image/png", "test-only-base64")), List.of(), List.of(),
                    List.of(), 1, outputLimit, true);
        }
        UnitRequest hostRequest() {
            var capture = ArgumentCaptor.forClass(UnitRequest.class); verify(host).start(capture.capture()); return capture.getValue();
        }
        UnitRouteRow storedRoute() {
            var capture = ArgumentCaptor.forClass(UnitRouteRow.class); verify(tasks).insertUnit(any(), capture.capture(), eq(NOW)); return capture.getValue();
        }
    }

    @Test void exactInstructionsAndContentReachTheActualHostBoundaryByteForByteWithoutPurposePrefix() {
        var f = new Fixture(65536, false);
        String id = f.service.start(f.exact(32768));
        var request = f.hostRequest();
        assertEquals(SYSTEM, request.instructions()); assertEquals(CONTENT, request.text());
        assertFalse(request.instructions().contains("单元用途：")); assertEquals("STUDIO", request.purpose());
        assertEquals("user:7", request.billingAccount()); assertEquals(id, request.unitId());
        assertEquals(32768, request.route().maxOutputTokens()); assertEquals(32768, f.storedRoute().maxOutputTokens());
        assertEquals(128000, request.route().contextWindow()); assertEquals("high", request.route().reasoningEffort());
        assertEquals("https://frozen.invalid/v1", request.route().baseUrl()); assertEquals("test-only-key", request.route().apiKey());
        assertEquals("upstream-exact-model", request.route().model()); assertEquals("参考图", request.images().getFirst().name());
        verify(f.tasks).markUnitRunning(id); verify(f.transactions).commit(any());
    }

    @Test void requestedOutputLimitIsBoundedByModelConfigurationAndPersistedBeforeHostStart() {
        for (int requested : List.of(8192, 32768, 1000000)) {
            var f = new Fixture(16000, false); f.service.start(f.exact(requested));
            int expected = Math.min(16000, requested);
            assertEquals(expected, f.hostRequest().route().maxOutputTokens()); assertEquals(expected, f.storedRoute().maxOutputTokens());
            var order = inOrder(f.tasks, f.host);
            order.verify(f.tasks).insertUnit(any(), any(), eq(NOW)); order.verify(f.tasks).link(eq(42L), isNull(), anyString(), isNull(), isNull(), eq(NOW));
            order.verify(f.host).start(any());
        }
    }

    @Test void exactRequestWithNoExplicitOutputLimitKeepsTheConfiguredDefault() {
        var f = new Fixture(24000, false); f.service.start(f.exact(null));
        assertEquals(24000, f.hostRequest().route().maxOutputTokens()); assertEquals(24000, f.storedRoute().maxOutputTokens());
        assertEquals(SYSTEM, f.hostRequest().instructions());
        assertNull(f.hostRequest().outputSchema());
    }

    @Test void nativeOutputSchemaReachesHostUnchangedWithoutGrantingAnyBusinessTool() {
        var f=new Fixture(16000,false);var original=f.exact(8192);
        Map<String,Object> schema=Map.of("type","object","properties",Map.of("description",Map.of("type","string","maxLength",2000)),
                "required",List.of("description"),"additionalProperties",false);
        var request=new AgentUnitService.StartRequest(original.userId(),original.task(),original.projectId(),original.purpose(),
                original.referenceVideoId(),original.creatorId(),original.agentMessageId(),original.model(),original.reasoningEffort(),
                "只使用submit_result提交文字结果",original.text(),List.of(),List.of(),List.of(),List.of(),4,8192,false,null,schema);
        f.service.start(request);var host=f.hostRequest();
        assertSame(schema,host.outputSchema());assertEquals(schema,host.outputSchema());
        assertTrue(host.tools().isEmpty());assertTrue(host.skillNames().isEmpty());assertTrue(host.inlineSkills().isEmpty());
        assertEquals(4,host.maxSteps());assertEquals(8192,host.route().maxOutputTokens());
        var mapper=JsonMapper.builder().build();
        assertEquals(mapper.readTree(mapper.writeValueAsString(schema)),mapper.readTree(mapper.writeValueAsString(host)).path("outputSchema"));
    }

    @Test void oldSixteenArgumentConstructorKeepsPurposePrefixConfiguredDefaultAndInlineSkills() {
        var f = new Fixture(16000, false);
        var skills = List.of(new InlineSkill("creator-original", "原规则"));
        var request = new AgentUnitService.StartRequest(7, f.task, 4L, "ANALYSE", null, null, null, f.model, "high", SYSTEM,
                CONTENT, null, List.of("legacy-skill"), skills, List.of("legacy-tool"), 6);
        assertNull(request.maxOutputTokens()); assertFalse(request.exactInstructions()); f.service.start(request);
        var host = f.hostRequest(); assertEquals("单元用途：ANALYSE\n" + SYSTEM, host.instructions()); assertEquals(CONTENT, host.text());
        assertEquals(16000, host.route().maxOutputTokens()); assertEquals(skills, host.inlineSkills()); assertEquals(List.of(), host.images());
        assertEquals(List.of("legacy-skill"), host.skillNames()); assertEquals(List.of("legacy-tool"), host.tools()); assertEquals(6, host.maxSteps());
    }

    @Test void oldFifteenArgumentConstructorKeepsLegacyDefaultsAndEmptyInlineSkills() {
        var f = new Fixture(12000, false);
        var request = new AgentUnitService.StartRequest(7, f.task, 4L, "CHAT", null, null, null, f.model, null, SYSTEM,
                CONTENT, null, List.of(), List.of(), 8);
        assertNull(request.maxOutputTokens()); assertFalse(request.exactInstructions()); assertEquals(List.of(), request.inlineSkills());
        f.service.start(request); var host = f.hostRequest();
        assertEquals("单元用途：CHAT\n" + SYSTEM, host.instructions()); assertEquals(12000, host.route().maxOutputTokens());
        assertEquals(List.of(), host.inlineSkills()); assertNull(host.route().reasoningEffort());
    }

    @Test void invalidRequestedOutputLimitsFailBeforeTaskRegistrationOrHostDispatch() {
        for (int limit : List.of(0, -1, Integer.MIN_VALUE)) {
            var f = new Fixture(16000, false);
            assertThrows(BusinessException.class, () -> f.service.start(f.exact(limit)));
            verify(f.tasks, never()).insertUnit(any(), any(), any()); verify(f.host, never()).start(any());
        }
    }

    @Test void developerSimulatorUsesTheSameExactPromptAndTokenBoundWithoutReadingRealSecrets() {
        var f = new Fixture(16000, true); f.service.start(f.exact(8192));
        var host = f.hostRequest(); assertEquals(SYSTEM, host.instructions()); assertEquals(CONTENT, host.text());
        assertEquals(8192, host.route().maxOutputTokens()); assertTrue(host.route().isDev());
        assertEquals("http://127.0.0.1:19999/dev", host.route().baseUrl()); assertNull(host.route().apiKey());
        verify(f.secrets, never()).forTextModel(any());
    }
    private static AgentUnitService.StartRequest withProof(Fixture fixture,AgentUnitService.TextRouteProof proof) {
        var value=fixture.exact(8192);
        return new AgentUnitService.StartRequest(value.userId(),value.task(),value.projectId(),value.purpose(),value.referenceVideoId(),value.creatorId(),value.agentMessageId(),
                value.model(),value.reasoningEffort(),value.instructions(),value.text(),value.images(),value.skills(),value.inlineSkills(),value.tools(),value.maxSteps(),value.maxOutputTokens(),value.exactInstructions(),proof);
    }
    @Test void resolvedTransportProofPersistsOnlyUrlConnectionIdentityAndOneWayInlineCredentialDigest() {
        var f=new Fixture(16000,false);var proof=f.service.resolveTextRouteProof(f.model);
        assertEquals("https://frozen.invalid/v1",proof.baseUrl());assertNull(proof.apiKeyEnv());assertEquals(9L,proof.connectionId());
        assertEquals(Tokens.sha256("test-only-key"),proof.inlineKeySha256());
        assertEquals(proof,AgentUnitService.TextRouteProof.retained(proof.snapshot()));
        assertFalse(JsonMapper.builder().build().writeValueAsString(proof.snapshot()).contains("test-only-key"));
        assertNull(f.exact(8192).expectedRouteProof(),"the old eighteen-argument constructor preserves legacy callers");
    }
    @Test void changedResolvedUrlEnvironmentNameOrInlineKeyFailsBeforeRegistrationAndHostDispatch() {
        for(var changed:List.of(new TextCredentials("https://changed.invalid/v1",null,"test-only-key"),
                new TextCredentials("https://frozen.invalid/v1","CHANGED_ENV",null),new TextCredentials("https://frozen.invalid/v1",null,"changed-test-only-key"))) {
            var f=new Fixture(16000,false);var proof=f.service.resolveTextRouteProof(f.model);
            when(f.secrets.forTextModel(f.model)).thenReturn(changed);
            assertThrows(BusinessException.class,()->f.service.start(withProof(f,proof)));
            verify(f.tasks,never()).insertUnit(any(),any(),any());verify(f.host,never()).start(any());
        }
    }
    @Test void proofCheckAndActualDispatchUseTheSameSingleResolvedCredentialSnapshot() {
        var f=new Fixture(16000,false);var proof=f.service.resolveTextRouteProof(f.model);
        clearInvocations(f.secrets);
        when(f.secrets.forTextModel(f.model)).thenReturn(new TextCredentials("https://frozen.invalid/v1",null,"test-only-key"),
                new TextCredentials("https://never-read.invalid/v1",null,"never-read-key"));
        f.service.start(withProof(f,proof));
        verify(f.secrets,times(1)).forTextModel(f.model);assertEquals(proof.baseUrl(),f.hostRequest().route().baseUrl());
        assertEquals(Tokens.sha256(f.hostRequest().route().apiKey()),proof.inlineKeySha256());
    }
    @Test void heartbeatOnlyTouchesTheOriginalTaskWithoutReplacingProgressOrChangingBilling() {
        var f=new Fixture(16000,false);
        var unit=mock(com.vimix.workbench.model.WorkbenchRows.AgentUnitRow.class);
        when(unit.unitId()).thenReturn("original-unit");
        f.service.heartbeat(unit);
        verify(f.tasks).touchUnitTask("original-unit",NOW);
        verify(f.tasks,never()).unitProgress(anyString(),any());
        verify(f.tasks,never()).updateStatus(anyLong(),anyString(),any(),any(),any());
        verifyNoInteractions(f.billing,f.host);
    }

    @Test void missingOrMalformedRetainedProofCannotBeInferredFromTodaysRoute() {
        for(Object value:List.of(Map.of(),Map.of("version",1,"baseUrl","https://fixture.invalid","inlineKeySha256","plaintext"),
                Map.of("version",1,"baseUrl","https://fixture.invalid","connectionId",1.5)))
            assertThrows(BusinessException.class,()->AgentUnitService.TextRouteProof.retained(value));
        assertThrows(BusinessException.class,()->AgentUnitService.TextRouteProof.retained(null));
    }
}
