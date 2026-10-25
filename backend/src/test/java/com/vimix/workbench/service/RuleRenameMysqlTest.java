package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.analysis.controller.AnalysisController;
import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.AnalysisTaskService;
import com.vimix.analysis.service.RuleService;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.CreatorSyncService;
import com.vimix.creator.service.SourceClient;
import com.vimix.creator.service.SourceConnectionService;
import com.vimix.creator.service.SourceMediaService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.catalina.startup.Tomcat;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;

/** 真实 HTTP、MyBatis 唯一键与事务；沿用随机私有库，名称修改不得改变已有规则身份。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RuleRenameMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir Path serverRoot;
    private AnalysisMapper analyses;
    private CreatorMapper creatorRows;
    private RuleService rules;
    private CreatorService creators;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final CreatorRuleBody body = new CreatorRuleBody("新策略", "新结构", null, null, null, null, null, null, "STABLE");

    @BeforeAll void ruleServices() {
        var config = new Configuration(new Environment("rule-rename-private-test", new SpringManagedTransactionFactory(), jdbc.getDataSource()));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(AnalysisMapper.class); config.addMapper(CreatorMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        analyses = session.getMapper(AnalysisMapper.class); creatorRows = session.getMapper(CreatorMapper.class);
        creators = creatorService(creatorRows);
        rules = ruleService(analyses);
    }

    @Test void renameOverHttpKeepsVersionsAdoptionAndWorkbenchReferencesAndIsIdempotent() throws Exception {
        long owner = user(), other = user(); var sample = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(sample.versionId()).orElseThrow().ruleId();
        var before = rules.get(owner, ruleId);
        var project = projectService.create(owner, new ProjectService.Setup(sample.creatorId(), ProjectService.Mode.SAME_STYLE,
                ProjectService.ReplaceMode.NONE, "已选规则项目", null, sample.versionId()));
        try (var server = server(owner, other)) {
            var renamed = data(request(server, "PATCH", ruleId, "/name", "{\"name\":\"  访谈规则  \"}", "owner"));
            assertEquals(ruleId, renamed.path("rule").path("id").asLong());
            assertEquals("访谈规则", renamed.path("rule").path("seriesName").asString());
            assertEquals(sample.creatorId(), renamed.path("rule").path("creatorId").asLong());
            assertEquals(sample.versionId(), renamed.path("current").path("id").asLong());
            assertEquals(renamed, data(request(server, "PATCH", ruleId, "/name", "{\"name\":\"访谈规则\"}", "owner")));
        }
        var after = rules.get(owner, ruleId);
        assertEquals(before.versions(), after.versions());
        assertEquals(before.current(), after.current());
        assertEquals(before.rule().createdAt(), after.rule().createdAt());
        assertEquals(1, analyses.rules(owner, sample.creatorId()).size());
        assertEquals(sample.versionId(), projectService.get(owner, project.id()).ruleVersionId());
        var selections = projectService.selections(owner, project.id());
        assertEquals(1, selections.size()); assertEquals(sample.versionId(), selections.getFirst().itemId());
    }

    @Test void renameHttpChecksAuthenticationOwnershipTrimmedLengthAndSameCreatorUniqueNames() throws Exception {
        long owner = user(), other = user(); var first = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(first.versionId()).orElseThrow().ruleId();
        var second = rule(owner, first.creatorId(), "DRAFT");
        long secondRule = analyses.ruleVersion(second.versionId()).orElseThrow().ruleId();
        var anotherCreator = rule(owner, "ADOPTED");
        long otherCreatorRule = analyses.ruleVersion(anotherCreator.versionId()).orElseThrow().ruleId();
        try (var server = server(owner, other)) {
            String valid = "{\"name\":\"规则A\"}";
            assertEquals(401, request(server, "PATCH", ruleId, "/name", valid, null).statusCode());
            assertEquals(404, request(server, "PATCH", ruleId, "/name", valid, "other").statusCode());
            assertEquals(404, request(server, "PATCH", Long.MAX_VALUE, "/name", valid, "owner").statusCode());
            for (String invalid : List.of("{}", "{\"name\":null}", "{\"name\":\"  \"}", "{\"name\":\"" + "长".repeat(65) + "\"}")) {
                assertEquals(400, request(server, "PATCH", ruleId, "/name", invalid, "owner").statusCode());
            }
            String longName = "名".repeat(64);
            assertEquals(longName, data(request(server, "PATCH", ruleId, "/name", "{\"name\":\" " + longName + " \"}", "owner"))
                    .path("rule").path("seriesName").asString());
            data(request(server, "PATCH", ruleId, "/name", valid, "owner"));
            var conflict = request(server, "PATCH", secondRule, "/name", "{\"name\":\"规则a\"}", "owner");
            assertEquals(409, conflict.statusCode());
            assertEquals("CONFLICT", json.readTree(conflict.body()).path("code").asString());
            assertEquals("该博主下已有同名规则，请使用其他名称", json.readTree(conflict.body()).path("message").asString());
            assertEquals("规则A", data(request(server, "PATCH", otherCreatorRule, "/name", valid, "owner"))
                    .path("rule").path("seriesName").asString());
        }
    }

    @Test void savingBodyByStableIdAfterRenameCreatesOnlyANewVersionOfTheSameRule() throws Exception {
        long owner = user(), other = user(); var sample = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(sample.versionId()).orElseThrow().ruleId();
        var before = rules.get(owner, ruleId);
        rules.rename(owner, ruleId, "新名称");
        try (var server = server(owner, other)) {
            String request = json.writeValueAsString(new AnalysisController.EditExistingRuleRequest(body, List.of()));
            assertEquals(401, request(server, "POST", ruleId, "/versions", request, null).statusCode());
            assertEquals(404, request(server, "POST", ruleId, "/versions", request, "other").statusCode());
            assertEquals(400, request(server, "POST", ruleId, "/versions", "{}", "owner").statusCode());
            var saved = data(request(server, "POST", ruleId, "/versions", request, "owner"));
            assertEquals(ruleId, saved.path("ruleId").asLong());
            assertEquals(2, saved.path("versionNo").asInt());
            assertEquals("ADOPTED", saved.path("status").asString());
            assertTrue(saved.path("skillMarkdown").asString().contains("「新名称」"));
        }
        var after = rules.get(owner, ruleId);
        assertEquals("新名称", after.rule().seriesName()); assertEquals(2, after.versions().size());
        assertEquals(before.current().bodyJson(), analyses.ruleVersion(sample.versionId()).orElseThrow().bodyJson());
        assertEquals(before.current().skillMarkdown(), analyses.ruleVersion(sample.versionId()).orElseThrow().skillMarkdown());
        assertEquals("SUPERSEDED", analyses.ruleVersion(sample.versionId()).orElseThrow().status());
        assertEquals(1, analyses.rules(owner, sample.creatorId()).size());
    }

    @Test void concurrentSameCreatorNamesReturnOneConflictInsteadOfLeakingTheUniqueKeyFailure() throws Exception {
        long owner = user(); var first = rule(owner, "ADOPTED"); var second = rule(owner, first.creatorId(), "ADOPTED");
        long firstId = analyses.ruleVersion(first.versionId()).orElseThrow().ruleId();
        long secondId = analyses.ruleVersion(second.versionId()).orElseThrow().ruleId();
        var barrier = new CyclicBarrier(2);
        var racing = mock(AnalysisMapper.class, delegatesTo(analyses));
        doAnswer(call -> {
            var existing = analyses.ruleBySeries(call.getArgument(0), call.getArgument(1));
            barrier.await(5, TimeUnit.SECONDS); return existing;
        }).when(racing).ruleBySeries(first.creatorId(), "并发名称");
        var target = ruleService(racing);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> renameResult(target, owner, firstId));
            var b = executor.submit(() -> renameResult(target, owner, secondId));
            var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(1, results.stream().filter("OK"::equals).count());
            assertEquals(1, results.stream().filter("CONFLICT"::equals).count());
        }
        assertEquals(1, analyses.rules(owner, first.creatorId()).stream().filter(r -> "并发名称".equals(r.seriesName())).count());
        assertEquals(1, rules.get(owner, firstId).versions().size());
        assertEquals(1, rules.get(owner, secondId).versions().size());
    }

    @Test void renameWaitsForInFlightBodySaveWithoutChangingItsRuleOrVersionSnapshot() throws Exception {
        long owner = user(); var sample = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(sample.versionId()).orElseThrow().ruleId();
        String original = rules.get(owner, ruleId).rule().seriesName();
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var savingMapper = mock(AnalysisMapper.class, delegatesTo(analyses));
        doAnswer(call -> {
            var row = analyses.ruleForUpdate(owner, ruleId);
            locked.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return row;
        }).when(savingMapper).ruleForUpdate(owner, ruleId);
        var saving = ruleService(savingMapper);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var saved = executor.submit(() -> saving.saveVersionForRule(owner, ruleId, body, List.of()));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var renamed = executor.submit(() -> rules.rename(owner, ruleId, "保存后新名称"));
            try { assertThrows(TimeoutException.class, () -> renamed.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            var version = saved.get(10, TimeUnit.SECONDS);
            var result = renamed.get(10, TimeUnit.SECONDS);
            assertEquals(ruleId, version.ruleId()); assertEquals(2, version.versionNo());
            assertTrue(version.skillMarkdown().contains("「" + original + "」"));
            assertEquals("保存后新名称", result.rule().seriesName());
            assertEquals(version.id(), result.rule().currentVersionId());
            assertEquals(version, result.current());
        } finally { release.countDown(); }
        assertEquals(1, analyses.rules(owner, sample.creatorId()).size());
    }

    @Test void seriesSaveWithEarlierCreatorReadAllocatesAfterTheCommittedIdSaveUnderRepeatableRead() throws Exception {
        long owner = user(); var sample = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(sample.versionId()).orElseThrow().ruleId();
        String name = rules.get(owner, ruleId).rule().seriesName();
        var snapshotRead = new CountDownLatch(1); var resume = new CountDownLatch(1);
        var delayedCreatorRows = mock(CreatorMapper.class, delegatesTo(creatorRows));
        doAnswer(call -> {
            // CreatorService.get 的真实普通 SELECT 先于父规则行锁，建立旧入口的 RR 读视图。
            var row = creatorRows.find(owner, sample.creatorId());
            assertEquals("REPEATABLE-READ", jdbc.queryForObject("SELECT @@transaction_isolation", String.class));
            assertEquals(1, analyses.ruleVersions(ruleId).size());
            snapshotRead.countDown(); assertTrue(resume.await(5, TimeUnit.SECONDS)); return row;
        }).when(delayedCreatorRows).find(owner, sample.creatorId());
        var oldEntry = proxy(new RuleService(analyses, creatorService(delayedCreatorRows), json, clock), RuleService.class);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> oldEntry.saveVersion(owner, sample.creatorId(), name, body, List.of(), "USER", false));
            try {
                assertTrue(snapshotRead.await(5, TimeUnit.SECONDS));
                var second = rules.saveVersionForRule(owner, ruleId, body, List.of());
                assertEquals(2, second.versionNo());
            } finally { resume.countDown(); }
            var third = pending.get(10, TimeUnit.SECONDS);
            assertEquals(ruleId, third.ruleId()); assertEquals(3, third.versionNo());
            var current = rules.get(owner, ruleId);
            assertEquals(List.of(3, 2, 1), current.versions().stream().map(v -> v.versionNo()).toList());
            assertEquals(third.id(), current.rule().currentVersionId());
            assertEquals(1, current.versions().stream().filter(v -> "ADOPTED".equals(v.status())).count());
            assertEquals(1, analyses.rules(owner, sample.creatorId()).size());
        } finally { resume.countDown(); }
    }

    @Test void newSeriesAllocatesVersionOneWhenTheCurrentReadHasNoRows() {
        long owner = user(); var sample = rule(owner, "ADOPTED");
        var first = rules.saveVersion(owner, sample.creatorId(), "新建规则", body, List.of(), "AGENT", false);
        assertEquals(1, first.versionNo()); assertEquals("DRAFT", first.status());
        assertNull(rules.get(owner, first.ruleId()).current());
        var second = rules.saveVersionForRule(owner, first.ruleId(), body, List.of());
        assertEquals(first.ruleId(), second.ruleId()); assertEquals(2, second.versionNo());
        assertEquals(second.id(), rules.get(owner, first.ruleId()).rule().currentVersionId());
        assertEquals(2, analyses.rules(owner, sample.creatorId()).size());
    }

    @Test void seriesCreatedAfterEarlierCreatorReadIsLocatedByCurrentReadAndReceivesTheNextVersion() throws Exception {
        long owner = user(); var sample = rule(owner, "ADOPTED");
        var snapshotRead = new CountDownLatch(1); var resume = new CountDownLatch(1);
        var delayedCreatorRows = mock(CreatorMapper.class, delegatesTo(creatorRows));
        doAnswer(call -> {
            var row = creatorRows.find(owner, sample.creatorId());
            assertEquals("REPEATABLE-READ", jdbc.queryForObject("SELECT @@transaction_isolation", String.class));
            assertTrue(analyses.ruleBySeries(sample.creatorId(), "并发新系列").isEmpty());
            snapshotRead.countDown(); assertTrue(resume.await(5, TimeUnit.SECONDS)); return row;
        }).when(delayedCreatorRows).find(owner, sample.creatorId());
        var oldEntry = proxy(new RuleService(analyses, creatorService(delayedCreatorRows), json, clock), RuleService.class);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> oldEntry.saveVersion(owner, sample.creatorId(), "并发新系列", body, List.of(), "USER", false));
            com.vimix.analysis.model.AnalysisModels.RuleVersionRow first;
            try {
                assertTrue(snapshotRead.await(5, TimeUnit.SECONDS));
                first = rules.saveVersion(owner, sample.creatorId(), "并发新系列", body, List.of(), "USER", false);
                assertEquals(1, first.versionNo());
            } finally { resume.countDown(); }
            var second = pending.get(10, TimeUnit.SECONDS);
            assertEquals(first.ruleId(), second.ruleId()); assertEquals(2, second.versionNo());
            var current = rules.get(owner, first.ruleId());
            assertEquals(List.of(2, 1), current.versions().stream().map(v -> v.versionNo()).toList());
            assertEquals(second.id(), current.rule().currentVersionId());
            assertEquals(2, analyses.rules(owner, sample.creatorId()).size());
        } finally { resume.countDown(); }
    }

    @Test void adoptingAnEarlierVersionWaitsForBodySaveUsingTheSameParentFirstLockOrder() throws Exception {
        long owner = user(); var sample = rule(owner, "ADOPTED");
        long ruleId = analyses.ruleVersion(sample.versionId()).orElseThrow().ruleId();
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var savingMapper = mock(AnalysisMapper.class, delegatesTo(analyses));
        doAnswer(call -> {
            var row = analyses.ruleForUpdate(owner, ruleId);
            locked.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return row;
        }).when(savingMapper).ruleForUpdate(owner, ruleId);
        var saving = ruleService(savingMapper);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var saved = executor.submit(() -> saving.saveVersionForRule(owner, ruleId, body, List.of()));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var adopted = executor.submit(() -> rules.adopt(owner, sample.versionId()));
            try { assertThrows(TimeoutException.class, () -> adopted.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            var newVersion = saved.get(10, TimeUnit.SECONDS);
            assertEquals(sample.versionId(), adopted.get(10, TimeUnit.SECONDS).id());
            var current = rules.get(owner, ruleId);
            assertEquals(sample.versionId(), current.rule().currentVersionId());
            assertEquals("ADOPTED", current.current().status());
            assertEquals("SUPERSEDED", analyses.ruleVersion(newVersion.id()).orElseThrow().status());
            assertEquals(1, current.versions().stream().filter(v -> "ADOPTED".equals(v.status())).count());
        } finally { release.countDown(); }
    }

    private String renameResult(RuleService target, long owner, long id) {
        try { target.rename(owner, id, "并发名称"); return "OK"; }
        catch (BusinessException ex) {
            assertEquals(ErrorCode.CONFLICT, ex.code());
            assertEquals("该博主下已有同名规则，请使用其他名称", ex.getMessage());
            return ex.code().name();
        }
    }

    private RuleService ruleService(AnalysisMapper mapper) {
        return proxy(new RuleService(mapper, creators, json, clock), RuleService.class);
    }

    private CreatorService creatorService(CreatorMapper mapper) {
        return new CreatorService(mapper, mock(ReferenceMapper.class), mock(SourceClient.class), mock(SourceConnectionService.class),
                mock(SourceMediaService.class), mock(CapacityService.class), mock(CreatorSyncService.class), transaction(), clock,
                mock(StorageService.class));
    }

    private JsonNode data(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body()); return json.readTree(response.body()).path("data");
    }

    private HttpResponse<String> request(Server server, String method, long ruleId, String suffix, String body, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve("/api/v1/rules/" + ruleId + suffix)).timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @EnableWebMvc @org.springframework.context.annotation.Configuration static class HttpConfiguration { }

    private Server server(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString()); servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext(); new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(AnalysisController.class, () -> new AnalysisController(mock(AnalysisService.class), mock(AnalysisTaskService.class), rules));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions, mock(AdminAuthService.class), mock(VimixProperties.class)),
                new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); } catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    private record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception { try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); } }
    }
}
