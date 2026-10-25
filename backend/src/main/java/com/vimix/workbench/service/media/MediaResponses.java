package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.workbench.service.media.MediaAdapter.Poll;
import com.vimix.workbench.service.media.MediaAdapter.RejectedException;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** 创建、查询共用的响应语义；明确失败与无法确认是否受理分开，不从缺少 ID 推断未创建。 */
final class MediaResponses {
    static final Set<String> RUNNING = Set.of("queued", "pending", "in_progress", "processing", "running", "submitted", "not_start", "in_queue");
    static final Set<String> SUCCEEDED = Set.of("done", "completed", "succeeded", "success");
    private static final Set<String> FAILED = Set.of("failed", "failure", "cancelled", "canceled", "expired", "error", "rejected", "blocked", "content_filtered", "moderation_failed");
    private static final Set<String> CONTENT_STATUSES = Set.of("blocked", "content_filtered", "moderation_failed");
    private static final Set<String> CONTENT_CODES = Set.of("content_policy_violation", "moderation_blocked", "safety_violation", "content_filter", "content_filtered", "content_rejected",
            "sensitivecontentdetected", "inputimagesensitivecontentdetected", "inputtextsensitivecontentdetected", "outputimagesensitivecontentdetected", "outputvideosensitivecontentdetected");
    private static final Set<String> REJECTION_CODES = Set.of("invalid_request_error", "invalid_request", "invalid_parameter", "invalidargument", "bad_request", "authentication_error", "authenticationerror", "insufficient_quota", "permission_denied");
    private static final Set<String> RATE_LIMIT_CODES = Set.of("rate_limit_exceeded", "rate_limit_error", "ratelimitexceeded", "toomanyrequests", "throttling");
    private static final Set<String> TRANSIENT_QUERY_CODES = Set.of("server_error", "service_unavailable", "upstream_error", "upstream_unavailable", "rate_limit_exceeded", "rate_limit_error");

    private MediaResponses() { }

    static JsonNode result(JsonNode body) {
        if (body.path("data").path("data").isObject()) return body.path("data").path("data");
        JsonNode data = body.path("data");
        return data.isObject() && (data.has("status") || data.has("task_id") || data.has("id") || data.has("error")) ? data : body;
    }

    static String status(JsonNode body) {
        String status = text(result(body), "status");
        return (status.isBlank() ? text(body, "status") : status).toLowerCase(Locale.ROOT);
    }

    static String taskId(JsonNode body) {
        for (String field : List.of("task_id", "taskId", "id")) {
            for (JsonNode node : List.of(body, body.path("data"), body.path("data").path("data"))) {
                JsonNode id = node.path(field);
                if (id.isString() && validTaskId(id.asString())) return id.asString();
            }
        }
        return null;
    }

    static boolean validTaskId(String value) { return value != null && value.matches("[A-Za-z0-9_-]{1,200}"); }

    static boolean transientStatus(int status) { return status < 0 || status == 408 || status == 429 || status >= 500; }

    static void checkSubmission(String protocol, int httpStatus, JsonNode body) {
        String status = status(body);
        // 网关的 5xx status=error/failure 并不证明生成任务失败，不能因此释放或重建。
        boolean failed = FAILED.contains(status) && (httpStatus < 500 || !Set.of("error", "failure").contains(status));
        boolean error = hasError(body);
        if ((failed || error || httpStatus >= 400) && hasLiveOrResultEvidence(body)) {
            throw unknown("供应商响应同时包含受理或结果信息，需按原记录核实，不能重新提交", body);
        }
        if (failed) throw rejection(body, status, "供应商已明确返回生成失败", false);
        if (httpStatus >= 400 && hasAdmissionEvidence(body)) {
            throw unknown("供应商异常响应包含任务受理信息，需按原任务核实", body);
        }
        if (error && !hasAdmissionEvidence(body) && contentRejected(body)) {
            throw new RejectedException("CONTENT_REJECTED", "生成内容未通过上游审核，请调整内容后重试");
        }
        if (httpStatus == 503 && "yuanai-video".equals(protocol) && exactAccountRejection(body) && !hasAdmissionEvidence(body)) {
            throw new RejectedException("PROVIDER_UNAVAILABLE", "视频服务没有可用生成账号，未受理本次请求，请稍后重试", true);
        }
        // 408 表示创建响应超时，无法证明请求未进入上游；不自动重交。
        if (httpStatus == 408) throw unknown("提交响应超时，无法确认供应商是否已受理", body);
        if (httpStatus >= 500) throw new MediaSubmissionException(httpStatus, body);
        if (httpStatus >= 400) {
            String category = httpStatus == 429 ? "PROVIDER_UNAVAILABLE" : "PROVIDER_REJECTED";
            boolean retryable = httpStatus == 429 && RATE_LIMIT_CODES.contains(errorCode(body)) && !hasAdmissionEvidence(body);
            throw new RejectedException(category, "供应商拒绝请求（HTTP " + httpStatus + "）：" + errorText(body, httpStatus), retryable);
        }
        if (httpStatus < 200 || httpStatus >= 300) throw unknown("供应商返回非成功状态，需核对是否受理，不能重新提交", body);
        if (error) {
            if (!hasAdmissionEvidence(body) && REJECTION_CODES.contains(errorCode(body))) {
                throw new RejectedException("PROVIDER_REJECTED", "供应商拒绝生成请求：" + errorText(result(body), 0));
            }
            throw unknown("供应商返回错误但无法确认创建结果：" + errorText(result(body), 0), body);
        }
    }

    static Poll failurePoll(JsonNode body) {
        String status = status(body);
        // 部分供应商成功响应仍附带旧 error 字段，以明确状态和结果为准。
        if (RUNNING.contains(status) || SUCCEEDED.contains(status)) return null;
        if (FAILED.contains(status)) {
            RejectedException rejected = rejection(body, status, "供应商生成失败", false);
            return new Poll("FAILED", null, rejected.getMessage(), rejected.errorCode());
        }
        if (hasError(body) && contentRejected(body) && !hasLiveOrResultEvidence(body)) {
            return new Poll("FAILED", null, "生成内容未通过上游审核，请调整内容后重试", "CONTENT_REJECTED");
        }
        if (hasError(body) && TRANSIENT_QUERY_CODES.contains(errorCode(body))) {
            return new Poll("RUNNING", null, "上游查询暂时不可用，将按原任务自动重试");
        }
        return null;
    }

    private static RejectedException rejection(JsonNode body, String status, String prefix, boolean retryable) {
        if (CONTENT_STATUSES.contains(status) || contentRejected(body)) {
            return new RejectedException("CONTENT_REJECTED", "生成内容未通过上游审核，请调整内容后重试");
        }
        return new RejectedException("PROVIDER_REJECTED", prefix + "：" + errorText(result(body), 0), retryable);
    }

    private static UnknownResultException unknown(String message, JsonNode body) { return new UnknownResultException(message, taskId(body)); }

    private static boolean hasError(JsonNode body) {
        for (JsonNode node : List.of(body, result(body), body.path("data").path(0))) {
            JsonNode error = node.path("error");
            if (!error.isMissingNode() && !error.isNull() && (!error.isString() || !error.asString().isBlank())) return true;
        }
        return false;
    }

    private static String errorCode(JsonNode body) {
        for (JsonNode node : List.of(result(body), body, body.path("data").path(0))) {
            for (String field : List.of("code", "type")) {
                String code = text(node.path("error"), field).toLowerCase(Locale.ROOT);
                if (!code.isBlank()) return code;
            }
        }
        return "";
    }

    private static boolean contentRejected(JsonNode body) {
        for (JsonNode node : List.of(result(body), body, body.path("data").path(0))) {
            for (String field : List.of("code", "type")) {
                if (CONTENT_CODES.contains(text(node.path("error"), field).toLowerCase(Locale.ROOT))) return true;
            }
        }
        return false;
    }

    private static boolean exactAccountRejection(JsonNode body) {
        JsonNode error = body.path("error");
        JsonNode message = error.isString() ? error : error.path("message");
        return message.isString() && "No eligible Grok media accounts".equals(message.asString());
    }

    private static boolean hasLiveOrResultEvidence(JsonNode body) {
        for (JsonNode node : List.of(body, result(body))) {
            String status = text(node, "status").toLowerCase(Locale.ROOT);
            if (RUNNING.contains(status) || SUCCEEDED.contains(status)) return true;
        }
        return hasResultEvidence(body);
    }

    private static boolean hasResultEvidence(JsonNode node) {
        if (node.isObject()) {
            for (String field : List.of("video_url", "result_url", "url", "b64_json", "result", "results", "output", "outputs", "output_url", "video", "content")) {
                if (present(node.path(field))) return true;
            }
        }
        for (JsonNode child : node) if (hasResultEvidence(child)) return true;
        return false;
    }

    private static boolean hasAdmissionEvidence(JsonNode node) {
        if (node.isObject()) {
            for (String field : List.of("task_id", "taskId", "job_id", "jobId", "id", "status", "task", "created_at", "created", "progress")) {
                if (present(node.path(field))) return true;
            }
        }
        if (hasResultEvidence(node)) return true;
        for (JsonNode child : node) if (hasAdmissionEvidence(child)) return true;
        return false;
    }

    private static boolean present(JsonNode value) { return !value.isMissingNode() && !value.isNull() && (!value.isString() || !value.asString().isBlank()); }
}
