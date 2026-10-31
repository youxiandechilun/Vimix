package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.BusinessException;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlanArtifactPublisherMysqlTest extends ProjectConversationMysqlFixture {
    private PlanArtifactPublisher publisher() {
        return proxy(new PlanArtifactPublisher(projects, planService, json, clock), PlanArtifactPublisher.class);
    }

    @Test void realSavedPlanAppearsBeforeChatFinishesAndCompletionIsIdempotent() {
        long owner = user(); var project = project(owner); long plan = plan(project.id(), 1);
        long task = task(owner, project.id(), "CHAT", "RUNNING");
        var publisher = publisher(); publisher.publish(owner, project.id(), plan); publisher.publish(owner, project.id(), plan);
        assertEquals(1, count("project_message", project.id()));
        assertEquals("PLAN_READY", projects.find(owner, project.id()).orElseThrow().status());
        assertEquals("RUNNING", tasks.find(task).orElseThrow().status());
        var card = projects.messageByClientId(project.id(), "agent-plan-ready:" + plan).orElseThrow();
        assertEquals("PLAN", card.kind()); assertEquals("DONE", card.status());
        assertEquals(plan, json.readTree(card.payloadJson()).path("planVersionId").asLong());
    }

    @Test void concurrentFinalSaveAndCompletionOnlyPublishOneCard() throws Exception {
        long owner = user(); var project = project(owner); long plan = plan(project.id(), 1);
        var publisher = publisher();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> publisher.publish(owner, project.id(), plan));
            var second = executor.submit(() -> publisher.publish(owner, project.id(), plan));
            first.get(); second.get();
        }
        assertEquals(1, count("project_message", project.id()));
    }

    @Test void anotherProjectsPlanOrOwnerCannotPublishACard() {
        long owner = user(); var project = project(owner); var other = project(owner); long plan = plan(other.id(), 1);
        assertThrows(BusinessException.class, () -> publisher().publish(owner, project.id(), plan));
        assertThrows(BusinessException.class, () -> publisher().publish(user(), other.id(), plan));
        assertEquals(0, count("project_message", project.id())); assertEquals(0, count("project_message", other.id()));
    }
}
