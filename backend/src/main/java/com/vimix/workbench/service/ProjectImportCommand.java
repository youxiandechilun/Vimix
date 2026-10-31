package com.vimix.workbench.service;

import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.regex.Pattern;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Local database-operator command. No HTTP listeners, component scan, schedulers or model clients. */
public final class ProjectImportCommand {
    private static final Pattern LOCAL_JDBC = Pattern.compile("^jdbc:mysql://(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]+)?/[^?]+(?:\\?.*)?$", Pattern.CASE_INSENSITIVE);
    @Configuration(proxyBeanMethods=false)
    @Profile("local-project-import-command")
    @EnableConfigurationProperties(VimixProperties.class)
    static class ImportConfiguration { }
    private ProjectImportCommand() { }

    static Path requestPath(String[] args,Path workspace) {
        if(args.length!=2||!("--execute".equals(args[0])||"--check".equals(args[0])))throw new IllegalArgumentException("使用 --check <请求JSON文件> 回滚试运行，或 --execute <请求JSON文件> 明确执行本机项目导入");
        Path path=workspace.resolve(args[1]).toAbsolutePath().normalize();
        if(!path.startsWith(workspace)||!Files.isRegularFile(path))throw new IllegalArgumentException("导入请求必须是当前工作区内的普通文件");
        try { if(!path.toRealPath().startsWith(workspace.toRealPath()))throw new IllegalArgumentException("导入请求不能通过链接跳出当前工作区"); }
        catch(java.io.IOException failure){throw new IllegalArgumentException("导入请求无法读取");}
        return path;
    }
    static void localOnly(String environment,String jdbc) {
        if(!"local".equals(environment)||jdbc==null||!LOCAL_JDBC.matcher(jdbc).matches())
            throw new IllegalArgumentException("本机运维导入命令仅允许 local 环境及回环 MySQL；远程环境使用已鉴权管理员接口");
    }
    public static void main(String[] args) throws Exception {
        Path workspace=Path.of("").toAbsolutePath().normalize();
        if(!Files.isRegularFile(workspace.resolve("backend/pom.xml")))throw new IllegalArgumentException("请在 Vimix 工作区根目录运行");
        Path request=requestPath(args,workspace);
        if(Files.size(request)>64*1024)throw new IllegalArgumentException("导入请求过大");
        if(System.getenv("VIMIX_DATA_DIR")==null&&System.getProperty("VIMIX_DATA_DIR")==null)
            System.setProperty("VIMIX_DATA_DIR",workspace.resolve("data").toString());
        if(System.getenv("VIMIX_LOG_DIR")==null&&System.getProperty("VIMIX_LOG_DIR")==null)
            System.setProperty("VIMIX_LOG_DIR",workspace.resolve("logs").toString());
        // This intentionally registers just the immutable configuration record. The application
        // service graph is assembled below; background jobs cannot run in this process.
        try(var config=new SpringApplicationBuilder(ImportConfiguration.class).web(WebApplicationType.NONE)
                .profiles("local-project-import-command").logStartupInfo(false)
                .properties("spring.main.banner-mode=off","logging.level.root=ERROR").run()) {
            var properties=config.getBean(VimixProperties.class);
            var settings=config.getEnvironment();String jdbc=settings.getRequiredProperty("spring.datasource.url");
            localOnly(properties.environment(),jdbc);
            var source=new UnpooledDataSource("com.mysql.cj.jdbc.Driver",jdbc,
                    settings.getRequiredProperty("spring.datasource.username"),settings.getRequiredProperty("spring.datasource.password"));
            var mapping=new org.apache.ibatis.session.Configuration(new Environment("local-project-import",new SpringManagedTransactionFactory(),source));
            mapping.setMapUnderscoreToCamelCase(true);
            mapping.setArgNameBasedConstructorAutoMapping(true);
            for(Class<?> mapper:new Class<?>[]{StorageMapper.class,StudioCompositionMapper.class,CreationStudioMapper.class,AdminMapper.class})mapping.addMapper(mapper);
            var session=new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(mapping));
            var json=JsonMapper.builder().build();var clock=Clock.systemUTC();
            var storage=new StorageService(session.getMapper(StorageMapper.class),new MediaProbe(properties),properties,clock);
            var bindings=session.getMapper(StudioCompositionMapper.class);
            var service=new ProjectRecordImportService(new JdbcTemplate(source),new ProjectImportMediaCopier(storage,properties),storage,
                    new AdminAuthService(session.getMapper(AdminMapper.class),new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(),clock),json,clock,bindings,
                    new StudioVideoBindingService(bindings,session.getMapper(CreationStudioMapper.class),json,clock));
            var payload=json.readValue(Files.readString(request),ProjectRecordImportService.Request.class);
            boolean check="--check".equals(args[0]);
            var result=new TransactionTemplate(new DataSourceTransactionManager(source)).execute(transaction->{
                var imported=service.receiveLocal(payload);if(check)transaction.setRollbackOnly();return imported;
            });
            System.out.println((check?"PROJECT_IMPORT_CHECK ":"PROJECT_IMPORT_RESULT ")+json.writeValueAsString(result));
        }catch(BusinessException failure){System.err.println(failure.code()+": "+failure.getMessage());System.exit(2);}
    }
}
