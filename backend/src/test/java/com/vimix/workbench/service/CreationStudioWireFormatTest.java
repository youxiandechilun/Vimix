package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.config.JsonConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.CreationStudioModels.PublishPlan;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 用与HTTP相同的Boot自动配置mapper读取真实UI请求；不使用宽松的手工new mapper替代。 */
class CreationStudioWireFormatTest {
    private final ApplicationContextRunner context=new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(JsonConfig.class)
            .withPropertyValues("spring.jackson.time-zone=UTC");

    @Test void capturedUiRequestWithOmittedOptionalSpeechSpeedPublishesValidExecutionData() {
        context.run(application->{
            JsonMapper mapper=application.getBean(JsonMapper.class);
            var request=mapper.readValue(payload(),PublishPlan.class);
            assertEquals(2,request.draft().shots().size());
            assertEquals(7,request.draft().shots().getFirst().execution().speech().size());
            for(var shot:request.draft().shots()) {
                assertTrue(shot.execution().speech().stream().allMatch(cue->cue.speed()==1));
                assertDoesNotThrow(()->shot.execution().validate(shot.durationMs(),shot.copyText()));
            }
        });
    }

    @Test void nullSpeedUsesDefaultButExplicitSpeedKeepsItsValueAndValidation() {
        context.run(application->{
            JsonMapper mapper=application.getBean(JsonMapper.class);
            var root=mapper.readTree(payload());
            var cue=(ObjectNode)root.path("draft").path("shots").get(0).path("execution").path("speech").get(0);
            cue.putNull("speed");
            assertEquals(1,mapper.treeToValue(root,PublishPlan.class).draft().shots().getFirst().execution().speech().getFirst().speed());
            cue.put("speed",1.25);
            var valid=mapper.treeToValue(root,PublishPlan.class).draft().shots().getFirst();
            assertEquals(1.25,valid.execution().speech().getFirst().speed());
            assertDoesNotThrow(()->valid.execution().validate(valid.durationMs(),valid.copyText()));
            cue.put("speed",0.2);
            var invalid=mapper.treeToValue(root,PublishPlan.class).draft().shots().getFirst();
            assertThrows(BusinessException.class,()->invalid.execution().validate(invalid.durationMs(),invalid.copyText()));
        });
    }

    @Test void compatibilityForSpeedDoesNotDisableRequiredTimingValidation() {
        context.run(application->{
            JsonMapper mapper=application.getBean(JsonMapper.class);
            var root=mapper.readTree(payload());
            var cue=(ObjectNode)root.path("draft").path("shots").get(0).path("execution").path("speech").get(0);
            cue.putNull("endMs");
            assertThrows(RuntimeException.class,()->mapper.treeToValue(root,PublishPlan.class));
        });
    }

    private static String payload() throws IOException {
        try(var stream=CreationStudioWireFormatTest.class.getResourceAsStream("/creation-studio/ui-plan-publish.json")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
}
