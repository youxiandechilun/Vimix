package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.mapper.AgentTranscriptMapper;
import com.vimix.agent.mapper.AgentPlanDraftMapper;
import com.vimix.analysis.mapper.AnalysisSubmissionMapper;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.MediaRecoveryMapper;
import com.vimix.workbench.mapper.GenerationQualityMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.common.config.SecretResolver;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.model.SdkBillingModels.Charge;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.RecordRequest;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.service.TaskCreationService;
import com.vimix.workbench.service.ChatStreamHub;
import com.vimix.workbench.service.ChatStreamService;
import com.vimix.workbench.service.ChatProcessService;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/** 随机本机私有库，永不对日常数据库迁移或删除。使用真实 Spring 事务代理验证。 */
abstract class SdkBillingMysqlFixture {
    private final String database = "vimix_sdk_billing_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AtomicLong ids = new AtomicLong(100);
    private UnpooledDataSource control;
    private UnpooledDataSource source;
    protected DataSourceTransactionManager manager;
    protected AnalysisSubmissionMapper analysisSubmissions;
    protected ReferenceMapper references;
    protected UserTaskMapper userTasks;
    protected BillingMapper authorizations;
    protected CreditMapper credits;
    protected SdkBillingMapper calls;
    protected TaskMapper tasks;
    protected ProjectMapper projects;
    protected AgentTranscriptMapper transcripts;
    protected BillingService billing;
    protected SdkBillingService service;
    protected ModelCatalogService catalog;
    protected ChatStreamHub chatStreamHub;
    protected ChatStreamService chatStreams;
    protected AgentPlanDraftMapper planDrafts;
    protected ChatProcessService chatProcesses;
    protected PlanMapper chatPlans;
    protected StorageMapper storageObjects;
    protected WorkMapper workRows;
    protected GenerationReviewMapper generationReviews;
    protected GenerationInputMapper generationInputs;
    protected AutomaticVideoMapper automaticVideos;
    protected MediaRecoveryMapper mediaRecovery;
    protected GenerationQualityMapper generationQuality;

    @BeforeAll
    void fixture() throws Exception {
        String url = System.getenv("VIMIX_SDK_BILLING_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection c = control.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int schema = url.indexOf('/', "jdbc:mysql://".length());
        int query = url.indexOf('?', schema);
        String privateUrl = url.substring(0, schema + 1) + database + (query < 0 ? "" : url.substring(query));
        // Stored DATETIME values and production connections are UTC. Match that
        // contract so age-window tests do not inherit the developer machine zone.
        privateUrl += (privateUrl.contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=true";
        source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", privateUrl, user, password);
        try (Connection c = source.getConnection()) {
            ScriptRunner runner = new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : List.of("schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql",
                    "upgrade/004_comment_avatar.sql",
                    "upgrade/011_model_connections.sql", "upgrade/012_sdk_billing.sql", "upgrade/013_model_catalog_deletion.sql",
                    "upgrade/015_agent_transcription_evidence.sql", "upgrade/019_user_task_entries.sql",
                    "upgrade/020_generation_review.sql", "upgrade/025_analysis_deletion.sql",
                    "upgrade/026_generation_dependencies.sql", "upgrade/027_automatic_video.sql", "upgrade/028_video_aspect_ratio.sql",
                    "upgrade/010_element_canvas.sql", "upgrade/022_project_creation_canvas.sql", "upgrade/030_canvas_creative_elements.sql",
                    "upgrade/031_generation_late_recovery.sql", "upgrade/032_video_execution_quality.sql", "upgrade/033_creation_studio.sql",
                    "upgrade/034_plan_reference_order.sql", "upgrade/035_creation_studio_ai.sql", "upgrade/036_studio_plan_origin.sql",
                    "upgrade/038_project_workspace.sql", "upgrade/039_studio_asset_description.sql",
                    "upgrade/040_studio_tail_frame.sql", "upgrade/041_studio_asset_identity_queue.sql", "upgrade/042_studio_original_prompt.sql",
                    "upgrade/045_chat_received_content.sql")) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        Configuration config = new Configuration(new Environment("sdk-billing-private-test",
                new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        for (Class<?> mapper : List.of(BillingMapper.class, CreditMapper.class, SdkBillingMapper.class, TaskMapper.class,
                ProjectMapper.class, AgentTranscriptMapper.class, AnalysisSubmissionMapper.class,
                ReferenceMapper.class, UserTaskMapper.class, StorageMapper.class, WorkMapper.class,
                GenerationReviewMapper.class, GenerationInputMapper.class, AutomaticVideoMapper.class, MediaRecoveryMapper.class, GenerationQualityMapper.class,
                AgentPlanDraftMapper.class, PlanMapper.class)) {
            config.addMapper(mapper);
        }
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        authorizations = session.getMapper(BillingMapper.class); credits = session.getMapper(CreditMapper.class);
        calls = session.getMapper(SdkBillingMapper.class); tasks = session.getMapper(TaskMapper.class);
        projects = session.getMapper(ProjectMapper.class);
        transcripts = session.getMapper(AgentTranscriptMapper.class);
        analysisSubmissions = session.getMapper(AnalysisSubmissionMapper.class);
        references = session.getMapper(ReferenceMapper.class);
        userTasks = session.getMapper(UserTaskMapper.class);
        storageObjects = session.getMapper(StorageMapper.class);
        workRows = session.getMapper(WorkMapper.class);
        generationReviews = session.getMapper(GenerationReviewMapper.class);
        generationInputs = session.getMapper(GenerationInputMapper.class);
        automaticVideos = session.getMapper(AutomaticVideoMapper.class);
        mediaRecovery = session.getMapper(MediaRecoveryMapper.class);
        generationQuality = session.getMapper(GenerationQualityMapper.class);
        chatStreamHub = new ChatStreamHub(Clock.systemUTC());
        chatStreams = new ChatStreamService(projects, tasks, chatStreamHub);
        planDrafts = session.getMapper(AgentPlanDraftMapper.class);
        chatProcesses = new ChatProcessService(planDrafts, tasks, tools.jackson.databind.json.JsonMapper.builder().build());
        chatPlans = session.getMapper(PlanMapper.class);
        chatProcesses.configurePlans(chatPlans, projects);
        chatStreams.configureProcesses(chatProcesses);
        manager = new DataSourceTransactionManager(source);
        catalog = mock(ModelCatalogService.class);
        when(catalog.model(99)).thenReturn(SdkBillingPolicyTest.model());
        when(catalog.price(99)).thenReturn(SdkBillingPolicyTest.price());
        billing = proxy(new BillingService(credits, authorizations, catalog, calls, Clock.systemUTC()), BillingService.class);
        service = proxy(new SdkBillingService(authorizations, calls, billing, catalog, tasks, Clock.systemUTC(),
                tools.jackson.databind.json.JsonMapper.builder().build()), SdkBillingService.class);
    }

    @AfterAll
    void cleanup() throws Exception {
        if (chatStreamHub != null) chatStreamHub.close();
        if (control != null && database.matches("vimix_sdk_billing_test_[a-f0-9]{32}")) {
            try (Connection c = control.getConnection(); Statement s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    private <T> T proxy(T service, Class<T> type) {
        ProxyFactory proxy = new ProxyFactory(service); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return type.cast(proxy.getProxy());
    }

    protected AgentUnitService units(AgentUnitService.CompletionHandler handler) {
        return new AgentUnitService(mock(AgentHostClient.class), tasks, billing, List.of(handler), Clock.systemUTC(),
                mock(SecretResolver.class), manager, chatStreams);
    }

    protected AgentUnitService units(AgentHostClient host) {
        return new AgentUnitService(host, tasks, billing, List.of(), Clock.systemUTC(), mock(SecretResolver.class), manager,
                chatStreams);
    }

    protected AgentUnitRow unit(long max) {
        // 本夹具同时允许真实业务创建自增任务/授权；下个样本ID须避开这些行。
        long highest = scalar("SELECT GREATEST(COALESCE((SELECT MAX(id) FROM user_account),0),"
                + "COALESCE((SELECT MAX(id) FROM business_task),0),"
                + "COALESCE((SELECT MAX(id) FROM billing_authorization),0),"
                + "COALESCE((SELECT MAX(id) FROM credit_batch),0))");
        long id = ids.updateAndGet(previous -> Math.max(previous + 1, highest + 1));
        sql("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (" + id + ",'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,updated_at) VALUES (" + id + ",1000000," + max + ",UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_batch(id,user_id,source_type,source_ref,total_micro,reserved_micro,credited_at) VALUES ("
                + id + "," + id + ",'GRANT','sdk-test-" + id + "',1000000," + max + ",UTC_TIMESTAMP(3))");
        sql("INSERT INTO billing_authorization(id,user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,status,created_at,updated_at)"
                + " VALUES (" + id + "," + id + ",'sdk-test','CHAT',99,99," + max + ",'RESERVED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO reservation_allocation(authorization_id,batch_id,reserved_micro) VALUES (" + id + "," + id + "," + max + ")");
        sql("INSERT INTO business_task(id,user_id,task_type,status,idempotency_key,authorization_id,model_config_id,price_version_id,created_at,updated_at)"
                + " VALUES (" + id + "," + id + ",'CHAT','RUNNING','sdk-test'," + id + ",99,99,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        userTasks.insertEntry(id, id);
        sql("INSERT INTO agent_unit(unit_id,user_id,task_id,purpose,token_hash,status,billing_model_code,billing_model,billing_adapter,"
                + "billing_context_window,billing_max_output_tokens,created_at) VALUES ('u" + id + "'," + id + "," + id + ",'CHAT','"
                + "0".repeat(64) + "','RUNNING','sdk-test','test-model','openai-completions',100,10,UTC_TIMESTAMP(3))");
        return tasks.unit("u" + id).orElseThrow();
    }

    protected Charge charge(AgentUnitRow u, String suffix) {
        return new Charge(u.unitId() + "-" + suffix, "user:" + u.userId(), "agent", "p-" + u.unitId(),
                "s-" + u.unitId(), "run-" + u.unitId(), "primary", "text", "test-model", "openai-completions", 999999L);
    }

    protected void record(AgentUnitRow unit, Charge charge, String status, long revision, Tokens tokens) {
        service.record(unit, new RecordRequest(charge, new Outcome(status, revision, tokens, null, null, null, "response")));
    }

    protected void sql(String statement) {
        Connection c = DataSourceUtils.getConnection(source);
        try (Statement s = c.createStatement()) { s.execute(statement); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
        finally { DataSourceUtils.releaseConnection(c, source); }
    }

    protected long scalar(String statement) {
        Connection c = DataSourceUtils.getConnection(source);
        try (Statement s = c.createStatement(); var rows = s.executeQuery(statement)) {
            assertTrue(rows.next()); return rows.getLong(1);
        } catch (Exception ex) { throw new IllegalStateException(ex); }
        finally { DataSourceUtils.releaseConnection(c, source); }
    }

    protected void script(String script) throws Exception {
        Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
        try (Connection c = source.getConnection(); Reader reader = Files.newBufferedReader(root.resolve(script))) {
            ScriptRunner runner = new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            runner.runScript(reader);
        }
    }

    protected TaskCreationService taskCreation() {
        return new TaskCreationService(tasks, userTasks, projects, new TransactionTemplate(manager));
    }
}
