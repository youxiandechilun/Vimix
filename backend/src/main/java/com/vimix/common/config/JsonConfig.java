package com.vimix.common.config;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;
import tools.jackson.databind.ser.std.ToStringSerializer;

/** 积分（*Micro）字段以十进制整数字符串输出，避免 JavaScript 大整数精度丢失。 */
@Configuration
public class JsonConfig {

    @Bean
    public JacksonModule microPointModule() {
        SimpleModule module = new SimpleModule("vimix-micro-point");
        module.setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config,
                    BeanDescription.Supplier beanDesc, List<BeanPropertyWriter> properties) {
                for (BeanPropertyWriter writer : properties) {
                    Class<?> raw = writer.getType().getRawClass();
                    if (writer.getName().endsWith("Micro") && (raw == long.class || raw == Long.class)) {
                        writer.assignSerializer(ToStringSerializer.instance);
                    }
                }
                return properties;
            }
        });
        return module;
    }
}
