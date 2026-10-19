package com.vimix.creator.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.vimix.creator.service.ReferenceService;
import com.vimix.creator.service.SourceClient;
import com.vimix.creator.service.SourceConnectionService;
import com.vimix.creator.service.SourceMediaService;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 仅使用连接私有临时表，验证标题筛选在SQL分页前生效；不修改持久业务数据。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_USAGE_TEST_JDBC_URL", matches = ".+")
class ReferenceMapperTitleSearchMysqlTest {
    private SqlSession session;
    private ReferenceMapper mapper;

    @BeforeEach
    void temporaryTable() throws Exception {
        String url = System.getenv("VIMIX_USAGE_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url,
                System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_USER", "root"),
                System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_PASSWORD", "123456"));
        var config = new Configuration(new Environment("temporary-reference-title-test", new JdbcTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(ReferenceMapper.class);
        session = new SqlSessionFactoryBuilder().build(config).openSession();
        try (Statement sql = session.getConnection().createStatement()) {
            sql.execute("SET time_zone = '+00:00'");
            sql.execute("CREATE TEMPORARY TABLE reference_video (id BIGINT PRIMARY KEY, user_id BIGINT, creator_id BIGINT NULL,"
                    + " platform VARCHAR(32), source_video_id VARCHAR(100), source_author_uid VARCHAR(100), source_author_name VARCHAR(100),"
                    + " title VARCHAR(300), description TEXT, share_url VARCHAR(1000), cover_object_id BIGINT, media_object_id BIGINT,"
                    + " media_status VARCHAR(20), duration_ms BIGINT, published_at DATETIME(3), like_count BIGINT, comment_count BIGINT,"
                    + " share_count BIGINT, collect_count BIGINT, metrics_fetched_at DATETIME(3), content_type VARCHAR(32),"
                    + " series_name VARCHAR(64), analysis_status VARCHAR(20), is_dev BOOLEAN, created_at DATETIME(3),"
                    + " KEY idx_reference_user (user_id, creator_id, id)) DEFAULT CHARSET=utf8mb4");
        }
        mapper = session.getMapper(ReferenceMapper.class);
    }

    @AfterEach
    void close() { if (session != null) session.close(); }

    private void insert(long id, long userId, Long creatorId, String title, String author, String analysis, String series) throws Exception {
        try (var sql = session.getConnection().prepareStatement("INSERT INTO reference_video"
                + " (id,user_id,creator_id,platform,source_video_id,source_author_name,title,media_status,published_at,"
                + " analysis_status,series_name,is_dev,created_at) VALUES (?,?,?,'DOUYIN',?,?,?,'NOT_FETCHED',?,?,?,0,?)")) {
            sql.setLong(1, id);
            sql.setLong(2, userId);
            sql.setObject(3, creatorId);
            sql.setString(4, "video-" + id);
            sql.setString(5, author);
            sql.setString(6, title);
            sql.setTimestamp(7, Timestamp.from(Instant.parse("2026-10-19T00:00:00Z").plusSeconds(id)));
            sql.setString(8, analysis);
            sql.setString(9, series);
            sql.setTimestamp(10, Timestamp.from(Instant.parse("2026-10-19T00:00:00Z")));
            sql.executeUpdate();
        }
    }

    @Test
    void strictTitleDoesNotMatchTheAuthorAndLegacyKeywordStillDoes() throws Exception {
        insert(1, 1, 7L, "普通内容", "目标作者", "NONE", "系列");
        insert(2, 1, 7L, "目标作品", "普通作者", "NONE", "系列");
        insert(3, 2, 7L, "目标他人作品", "普通作者", "NONE", "系列");
        var strict = mapper.listFiltered(1, 7L, null, null, null, "目标", "time", 20, 0);
        assertEquals(List.of(2L), strict.stream().map(r -> r.id()).toList());
        assertEquals(1, mapper.countFiltered(1, 7L, null, null, null, "目标"));
        assertEquals(List.of(2L, 1L), mapper.list(1, 7L, null, null, "目标", "time", 20, 0).stream().map(r -> r.id()).toList());
        assertEquals(2, mapper.count(1, 7L, null, null, "目标"));
    }

    @Test
    void titleFilteringPrecedesPaginationAndCombinesWithAllExistingFilters() throws Exception {
        for (int i = 1; i <= 40; i++) insert(i, 1, 7L, i == 5 || i == 25 ? "目标作品" : "普通作品", "匹配作者", "NONE", "系列A");
        insert(41, 1, 8L, "目标作品", "匹配作者", "NONE", "系列A");
        insert(42, 1, 7L, "目标作品", "匹配作者", "NONE", "系列B");
        insert(43, 1, 7L, "目标作品", "匹配作者", "DONE", "系列A");
        insert(44, 2, 7L, "目标作品", "匹配作者", "NONE", "系列A");
        insert(45, 1, null, "目标作品", "匹配作者", "NONE", "系列A");
        assertEquals(2, mapper.countFiltered(1, 7L, "NONE", "系列A", "作者", "目标"));
        assertEquals(25, mapper.listFiltered(1, 7L, "NONE", "系列A", "作者", "目标", "time", 1, 0).getFirst().id());
        assertEquals(5, mapper.listFiltered(1, 7L, "NONE", "系列A", "作者", "目标", "time", 1, 1).getFirst().id());
        assertTrue(mapper.listFiltered(1, 7L, "NONE", "系列A", "作者", "目标", "time", 1, 2).isEmpty());
        assertEquals(0, mapper.countFiltered(1, 7L, "NONE", "系列A", "不匹配作者", "目标"));
        assertEquals(45, mapper.listFiltered(1, 0L, null, null, null, "目标", "time", 20, 0).getFirst().id());
    }

    @Test
    void literalWildcardCharactersAreEscapedByTheServiceForBothListAndCount() throws Exception {
        insert(1, 1, 7L, "100%_! 完整标题", "作者", "NONE", null);
        insert(2, 1, 7L, "100xyzQ! 近似标题", "作者", "NONE", null);
        insert(3, 1, 7L, "100%ab! 近似标题", "作者", "NONE", null);
        insert(4, 2, 7L, "100%_! 他人标题", "作者", "NONE", null);
        var service = new ReferenceService(mapper, mock(CreatorMapper.class), mock(SourceClient.class),
                mock(SourceConnectionService.class), mock(SourceMediaService.class), Clock.systemUTC());
        var result = service.list(1, 7L, null, null, null, " 100%_! ", "time", 1, 20);
        assertEquals(1, result.total());
        assertEquals(List.of(1L), result.list().stream().map(r -> r.id()).toList());
    }
}
