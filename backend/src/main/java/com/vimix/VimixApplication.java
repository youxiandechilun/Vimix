package com.vimix;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@MapperScan(basePackages = "com.vimix", annotationClass = org.apache.ibatis.annotations.Mapper.class)
public class VimixApplication {

    public static void main(String[] args) {
        SpringApplication.run(VimixApplication.class, args);
    }
}
