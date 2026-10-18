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
