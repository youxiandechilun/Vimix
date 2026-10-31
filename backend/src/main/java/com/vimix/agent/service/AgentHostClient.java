package com.vimix.agent.service;

import com.vimix.agent.model.AgentModels.UnitRequest;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 调用本机 agent-host 内部接口；不向客户端暴露宿主地址或令牌。 */
@Component
public class AgentHostClient {

    public record Recovery(String unitId, String state, boolean executionEnded, boolean billingConfirmed) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .proxy(HttpClient.Builder.NO_PROXY).build();
    private final JsonMapper json;
    private final VimixProperties properties;

    public AgentHostClient(JsonMapper json, VimixProperties properties) {
        this.json = json;
        this.properties = properties;
    }

    public void start(UnitRequest request) {
        HttpResponse<String> response = post("/units", json.writeValueAsString(request));
        if (response.statusCode() == 202) {
            return;
        }
        String message = "Agent 服务拒绝了本次请求";
        try {
            JsonNode node = json.readTree(response.body());
            if (node.hasNonNull("message")) {
                message = node.get("message").asString();
            }
        } catch (RuntimeException ignored) {
            // 保留通用说明
        }
        throw new BusinessException(response.statusCode() == 503 ? ErrorCode.MODEL_UNAVAILABLE : ErrorCode.AGENT_UNAVAILABLE,
                message);
    }

    public boolean cancel(String unitId) {
        try {
            return post("/units/" + unitId + "/cancel", "{}").statusCode() == 200;
        } catch (BusinessException ex) {
            return false;
        }
    }

    /** Only queries or redelivers the original receipt; never starts a new model run. */
    public Recovery recovery(String unitId, boolean redeliver) {
        String path = "/units/" + java.net.URLEncoder.encode(unitId, java.nio.charset.StandardCharsets.UTF_8)
                + (redeliver ? "/recover" : "/recovery");
        HttpResponse<String> response;
        if (redeliver) response = post(path, "{}");
        else {
            HttpRequest request = HttpRequest.newBuilder(URI.create(properties.agentHostUrl() + path))
                    .timeout(Duration.ofSeconds(5)).header("X-Internal-Token", properties.internalToken()).GET().build();
            try { response = http.send(request, HttpResponse.BodyHandlers.ofString()); }
            catch (IOException ex) { throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "原任务服务暂不可达"); }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "原任务核实已中断");
            }
        }
        if (response.statusCode() == 404) return new Recovery(unitId, "UNAVAILABLE", false, false);
        if (response.statusCode() != 200 && response.statusCode() != 202)
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "暂时无法核实原任务");
        try {
            JsonNode result = json.readTree(response.body());
            if (!unitId.equals(result.path("unitId").asString())) throw new IllegalArgumentException("unit identity");
            String state = result.path("state").asString();
            if (!java.util.Set.of("RUNNING", "DELIVERY_PENDING", "DELIVERED", "UNAVAILABLE", "STOPPED").contains(state))
                throw new IllegalArgumentException("recovery state");
            return new Recovery(unitId, state, result.path("executionEnded").asBoolean(false), result.path("billingConfirmed").asBoolean(false));
        } catch (RuntimeException invalid) {
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "原任务状态暂不可用");
        }
    }

    public boolean stopWaiting(String unitId) {
        HttpResponse<String> response = post("/units/" + java.net.URLEncoder.encode(unitId,
                java.nio.charset.StandardCharsets.UTF_8) + "/stop-waiting", "{}");
        if (response.statusCode() != 200) throw new BusinessException(ErrorCode.CONFLICT, "原任务仍可能执行，请先核实原任务");
        try {
            JsonNode result = json.readTree(response.body());
            return unitId.equals(result.path("unitId").asString()) && result.path("executionEnded").asBoolean(false)
                    && java.util.Set.of("STOPPED", "ALREADY_STOPPED").contains(result.path("state").asString());
        } catch (RuntimeException invalid) {
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "原任务停止状态暂未确认，请再次核实");
        }
    }

    public JsonNode health() {
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.agentHostUrl() + "/health"))
                .timeout(Duration.ofSeconds(3)).header("X-Internal-Token", properties.internalToken()).GET().build();
        try {
            return json.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "Agent 宿主未启动");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE);
        }
    }

    public String devSimulatorBaseUrl() {
        return properties.agentHostUrl() + "/dev-sim/v1";
    }

    private HttpResponse<String> post(String path, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.agentHostUrl() + path))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                .header("X-Internal-Token", properties.internalToken())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "Agent 宿主未启动或不可达");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE);
        }
    }
}
