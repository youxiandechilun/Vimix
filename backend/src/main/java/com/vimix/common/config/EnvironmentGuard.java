package com.vimix.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 阻止非本机环境使用本机开发数据库账号、密码与默认密钥。 */
@Component
public class EnvironmentGuard implements ApplicationRunner {

    private static final String LOCAL_DB_PASSWORD = "123456";

    private final VimixProperties properties;
    private final String dbUser;
    private final String dbPassword;

    public EnvironmentGuard(
            VimixProperties properties,
            @Value("${spring.datasource.username}") String dbUser,
            @Value("${spring.datasource.password}") String dbPassword) {
        this.properties = properties;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (properties.isLocal()) {
            return;
        }
        if ("root".equals(dbUser) || LOCAL_DB_PASSWORD.equals(dbPassword)) {
            throw new IllegalStateException("非本机环境禁止使用本机开发数据库账号或密码");
        }
        if (properties.internalToken().startsWith("local-") || properties.credentialKey().startsWith("local-")) {
            throw new IllegalStateException("非本机环境必须通过外部配置提供内部令牌与凭据加密密钥");
        }
    }
}
