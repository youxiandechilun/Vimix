package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ElementBindingMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.ProjectConversationMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 真实 MySQL 和 Spring 事务代理；只创建和清理随机私有库，不连接日常业务库。 */
abstract class ProjectConversationMysqlFixture {
    private final String database = "vimix_chat_org_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AtomicLong users = new AtomicLong(1000);
    private UnpooledDataSource control;
    protected JdbcTemplate jdbc;
    protected DataSourceTransactionManager manager;
    protected ProjectMapper projects;
    protected ProjectConversationMapper conversations;
    protected PlanMapper plans;
    protected ElementBindingMapper elementBindings;
    protected TaskMapper tasks;
    protected UserTaskMapper userTasks;
    protected GenerationInputMapper generationInputs;
    protected SqlSessionTemplate session;
    protected ProjectService projectService;
    protected ProjectConversationService service;
    protected PlanService planService;
    protected final JsonMapper json = JsonMapper.builder().build();
    protected final Clock clock = Clock.systemUTC();

    @BeforeAll void fixture() throws Exception {
        String url = System.getenv("VIMIX_SDK_BILLING_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection c = control.getConnection(); Statement statement = c.createStatement()) {
            statement.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int start = url.indexOf('/', "jdbc:mysql://".length()), query = url.indexOf('?', start);
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url.substring(0, start + 1) + database
                + (query < 0 ? "" : url.substring(query)), user, password);
        jdbc = new JdbcTemplate(source);
        try (Connection c = source.getConnection()) {
            ScriptRunner runner = new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : List.of("schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/023_unified_creative_state.sql",
                    "upgrade/010_element_canvas.sql", "upgrade/012_sdk_billing.sql", "upgrade/019_user_task_entries.sql",
                    "upgrade/020_generation_review.sql", "upgrade/021_chat_organization.sql",
                    "upgrade/022_project_creation_canvas.sql", "upgrade/024_audio_timeline_speech.sql",
                    "upgrade/025_analysis_deletion.sql", "upgrade/026_generation_dependencies.sql", "upgrade/027_automatic_video.sql",
                    "upgrade/028_video_aspect_ratio.sql", "upgrade/029_generation_continuation.sql",
                    "upgrade/030_canvas_creative_elements.sql", "upgrade/031_generation_late_recovery.sql", "upgrade/032_video_execution_quality.sql",
                    "upgrade/033_creation_studio.sql", "upgrade/034_plan_reference_order.sql", "upgrade/035_creation_studio_ai.sql",
                    "upgrade/036_studio_plan_origin.sql", "upgrade/038_project_workspace.sql", "upgrade/039_studio_asset_description.sql",
                    "upgrade/040_studio_tail_frame.sql", "upgrade/041_studio_asset_identity_queue.sql", "upgrade/042_studio_original_prompt.sql",
                    "upgrade/043_studio_workshop_origin.sql", "upgrade/044_reference_video_rules.sql")) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        var config = new Configuration(new Environment("chat-organization-private-test", new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        for (Class<?> mapper : List.of(ProjectMapper.class, ProjectConversationMapper.class, PlanMapper.class,
                TaskMapper.class, UserTaskMapper.class, GenerationInputMapper.class, ElementBindingMapper.class)) config.addMapper(mapper);
        session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        projects = session.getMapper(ProjectMapper.class); conversations = session.getMapper(ProjectConversationMapper.class);
        plans = session.getMapper(PlanMapper.class); tasks = session.getMapper(TaskMapper.class); userTasks = session.getMapper(UserTaskMapper.class);
        elementBindings = session.getMapper(ElementBindingMapper.class);
        generationInputs = session.getMapper(GenerationInputMapper.class);
        manager = new DataSourceTransactionManager(source);
        projectService = proxy(new ProjectService(projects, mock(CreatorService.class), mock(ReferenceService.class), clock,
                generationInputs), ProjectService.class);
        planService = proxy(new PlanService(plans, projectService, mock(AssetService.class), clock, projects), PlanService.class);
        service = conversationService(conversations, projects);
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_chat_org_test_[a-f0-9]{32}")) {
            try (Connection c = control.getConnection(); Statement statement = c.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    protected ProjectConversationService conversationService(ProjectConversationMapper mapper, ProjectMapper projectRows) {
        return proxy(new ProjectConversationService(mapper, projectRows, new ProjectForkCopier(mapper, projectRows, plans, json,
                mapper(com.vimix.workbench.mapper.ImageDesignMapper.class), mock(com.vimix.audio.service.AudioTimelineService.class)), clock),
                ProjectConversationService.class);
    }

    protected <T> T mapper(Class<T> type) {
        if (!session.getConfiguration().hasMapper(type)) session.getConfiguration().addMapper(type);
        return session.getMapper(type);
    }

    protected <T> T proxy(T value, Class<T> type) {
        var factory = new ProxyFactory(value); factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }

    protected long user() {
        long id = users.incrementAndGet();
        jdbc.update("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (?, '私库聊天测试', UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", id);
        return id;
    }

    protected ProjectRow project(long userId) {
        return projectService.create(userId, new ProjectService.Setup(null, ProjectService.Mode.SAME_STYLE,
                ProjectService.ReplaceMode.NONE, "聊天测试", null, null));
    }

    protected long message(long projectId, String kind, String content, String payload) {
        var key = new GeneratedId();
        projects.insertMessage(key, projectId, "AGENT", kind, content, payload, null, "DONE", Instant.parse("2026-10-01T00:00:00Z"));
        return key.value();
    }

    protected long plan(long projectId, int version) {
        var key = new GeneratedId(); var now = clock.instant();
        plans.insert(key, new PlanRow(0, projectId, version, "DRAFT", "方案" + version, "主题", "文案", "配音", "字幕",
                "保留说明", "调整说明", "AGENT", false, now, null), now);
        var shot = new GeneratedId();
        plans.insertShot(shot, new ShotRow(0, key.value(), 1, 3000, "画面", "口播", "字幕", "声音", "TEXT_TO_IMAGE",
                "图片提示词", "00:00-00:03", true));
        plans.insertShotAsset(shot.value(), 501, "INPUT");
        return key.value();
    }

    protected long task(long userId, long projectId, String type, String status) {
        var key = new GeneratedId(); var now = clock.instant();
        tasks.insert(key, new TaskRow(0, userId, projectId, null, type, status, UUID.randomUUID().toString(), null,
                null, null, null, null, null, null, null, null, null, null, false, now, now), now);
        return key.value();
    }

    protected long count(String table, long projectId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE project_id=?", Long.class, projectId);
    }

    protected TransactionTemplate transaction() { return new TransactionTemplate(manager); }
    protected String key() { return UUID.randomUUID().toString(); }

    protected record RuleSample(long creatorId, long versionId) { }

    protected RuleSample rule(long userId, String status) {
        String uid = key();
        jdbc.update("INSERT INTO creator(user_id,platform,source_uid,nickname,home_url,sync_status,created_at)"
                + " VALUES(?,'test',?,'规则测试博主','https://fixture.invalid','IDLE',UTC_TIMESTAMP(3))", userId, uid);
        long creator = jdbc.queryForObject("SELECT id FROM creator WHERE user_id=? AND source_uid=?", Long.class, userId, uid);
        return rule(userId, creator, status);
    }

    protected RuleSample rule(long userId, long creatorId, String status) {
        String series = key();
        jdbc.update("INSERT INTO creator_rule(user_id,creator_id,series_name,created_at) VALUES(?,?,?,UTC_TIMESTAMP(3))", userId, creatorId, series);
        long rule = jdbc.queryForObject("SELECT id FROM creator_rule WHERE creator_id=? AND series_name=?", Long.class, creatorId, series);
        jdbc.update("INSERT INTO creator_rule_version(rule_id,version_no,status,body_json,skill_markdown,sample_count,author,created_at)"
                + " VALUES(?,1,?,'{\"strategy\":\"策略\",\"structure\":\"结构\"}','规则测试',1,'USER',UTC_TIMESTAMP(3))", rule, status);
        long version = jdbc.queryForObject("SELECT id FROM creator_rule_version WHERE rule_id=?", Long.class, rule);
        if ("ADOPTED".equals(status)) jdbc.update("UPDATE creator_rule SET current_version_id=? WHERE id=?", version, rule);
        return new RuleSample(creatorId, version);
    }

    protected long analysis(long userId, Long creatorId) {
        long reference = reference(userId, creatorId);
        jdbc.update("INSERT INTO video_analysis(reference_video_id,user_id,version_no,status,summary,report_json,created_at)"
                + " VALUES(?,?,1,'COMPLETE','隔离摘要','{\"transcript\":[]}',UTC_TIMESTAMP(3))", reference, userId);
        return jdbc.queryForObject("SELECT id FROM video_analysis WHERE reference_video_id=?", Long.class, reference);
    }

    protected long reference(long userId, Long creatorId) {
        String source = key();
        jdbc.update("INSERT INTO reference_video(user_id,creator_id,platform,source_video_id,title,share_url,media_status,analysis_status,created_at)"
                + " VALUES(?,?,'test',?,'隔离视频','https://fixture.invalid','NOT_FETCHED','DONE',UTC_TIMESTAMP(3))", userId, creatorId, source);
        return jdbc.queryForObject("SELECT id FROM reference_video WHERE user_id=? AND source_video_id=?", Long.class, userId, source);
    }
}
