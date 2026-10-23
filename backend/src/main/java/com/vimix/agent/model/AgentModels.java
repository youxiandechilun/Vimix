package com.vimix.agent.model;

import java.util.List;

/** Spring Boot ↔ agent-host 内部契约（与 agent-host/src/contracts.ts 对应）。 */
public final class AgentModels {

    private AgentModels() {
    }

    public record UnitRoute(String adapter, String model, String baseUrl, String apiKeyEnv, boolean acceptsImages,
            String reasoningEffort, List<String> supportedReasoningEfforts, int contextWindow, int maxOutputTokens,
            boolean isDev, String apiKey) {
        @Override public String toString() { return "UnitRoute[adapter=" + adapter + ", model=" + model + ", apiKey=[REDACTED]]"; }
    }

    public record UnitImage(String name, String mimeType, String base64) {
    }

    /** 后端生成的规则 Skill（SKILL.md 全文）；宿主只接受 creator- 前缀名称并限制大小。 */
    public record InlineSkill(String name, String source) {
    }

    public record UnitRequest(String unitId, String unitToken, String purpose, UnitRoute route, String instructions,
            String text, List<UnitImage> images, List<String> skillNames, List<InlineSkill> inlineSkills,
            List<String> tools, int maxSteps) {
    }

    public record StepUsage(String requestId, boolean reported, Long input, Long output, Long cacheRead, Long cacheWrite) {
    }

    public record UnitResult(String unitId, String status, String finalText, List<StepUsage> usages, String error,
            String sdkRunId, boolean cleaned) {
    }

    public record UnitEvent(String type, String text) {
    }

    public record ToolPart(String type, String text, String mimeType, String data) {

        public static ToolPart text(String text) {
            return new ToolPart("text", text, null, null);
        }

        public static ToolPart image(String mimeType, String base64) {
            return new ToolPart("image", null, mimeType, base64);
        }
    }

    public record ToolReply(List<ToolPart> content, boolean isError) {

        public static ToolReply ok(String text) {
            return new ToolReply(List.of(ToolPart.text(text)), false);
        }

        public static ToolReply error(String text) {
            return new ToolReply(List.of(ToolPart.text(text)), true);
        }
    }
}
