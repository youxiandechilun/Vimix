package com.vimix.workbench.service.media;

import static com.vimix.workbench.service.media.MediaHttp.errorText;
import static com.vimix.workbench.service.media.MediaHttp.text;

import com.vimix.workbench.service.media.MediaAdapter.Poll;
import com.vimix.workbench.service.media.MediaAdapter.RejectedException;
import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** 创建、查询共用的响应语义；明确失败与无法确认是否受理分开，不从缺少 ID 推断未创建。 */
final class MediaResponses {
    static final String IMAGE_ADMISSION_UNAVAILABLE = "MEDIA_UPSTREAM_UNAVAILABLE";
    static final Set<String> RUNNING = Set.of("queued", "pending", "in_progress", "processing", "running", "submitted", "not_start", "in_queue");
    static final Set<String> SUCCEEDED = Set.of("done", "completed", "succeeded", "success");
    private static final Set<String> FAILED = Set.of("failed", "failure", "cancelled", "canceled", "expired", "error", "rejected", "blocked", "content_filtered", "moderation_failed");
    private static final Set<String> CONTENT_STATUSES = Set.of("blocked", "content_filtered", "moderation_failed");
    private static final Set<String> CONTENT_CODES = Set.of("content_policy_violation", "moderation_blocked", "safety_violation", "content_filter", "content_filtered", "content_rejected",
            "sensitivecontentdetected", "inputimagesensitivecontentdetected", "inputtextsensitivecontentdetected", "outputimagesensitivecontentdetected", "outputvideosensitivecontentdetected");
    private static final Set<String> REJECTION_CODES = Set.of("invalid_request_error", "invalid_request", "invalid_parameter", "invalidargument", "bad_request", "authentication_error", "authenticationerror", "insufficient_quota", "permission_denied");
    private static final Set<String> RATE_LIMIT_CODES = Set.of("rate_limit_exceeded", "rate_limit_error", "ratelimitexceeded", "toomanyrequests", "throttling");
    private static final Set<String> NO_ACCOUNT_CODES = Set.of("no_available_account", "no_available_accounts", "no_eligible_account", "no_eligible_accounts", "no_eligible_grok_media_accounts", "account_unavailable");
    private static final Set<String> NO_GROUP_CODES = Set.of("no_available_group", "no_available_groups", "no_available_channel", "no_available_channels", "no_group", "no_channel", "group_not_found", "channel_not_found");
    private static final Set<String> OVERLOAD_CODES = Set.of("overloaded", "overloaded_error", "model_overloaded", "server_overloaded", "engine_overloaded", "capacity_exceeded");
    private static final Set<String> BALANCE_CODES = Set.of("insufficient_balance", "balance_insufficient", "insufficient_funds", "insufficient_credits", "insufficient_quota", "quota_exceeded", "user_quota_exhausted", "credit_balance_too_low", "billing_hard_limit_reached");
    private static final Set<String> NO_ACCOUNT_MESSAGES = Set.of("no eligible grok media accounts", "no available accounts", "no eligible accounts", "no available account", "no eligible account", "无可用账号", "没有可用账号", "没有可用的账号", "无可用账户", "没有可用账户", "没有可用的账户", "当前无可用账号");
    private static final Set<String> NO_GROUP_MESSAGES = Set.of("no available groups", "no available group", "no available channels", "no available channel", "no group available", "no channel available", "无可用分组", "没有可用分组", "没有可用的分组", "未找到可用分组", "无可用渠道", "没有可用渠道", "当前分组无可用渠道");
    private static final Set<String> OVERLOAD_MESSAGES = Set.of("model overloaded", "model is overloaded", "server overloaded", "the server is overloaded", "service overloaded", "the model is overloaded. please try again later", "the model is currently overloaded. please try again later", "模型过载", "模型已过载", "服务过载", "上游服务过载", "当前模型过载，请稍后重试");
    private static final Set<String> BALANCE_MESSAGES = Set.of("insufficient balance", "insufficient funds", "insufficient credits", "insufficient quota", "your account balance is insufficient", "user quota not enough", "余额不足", "账户余额不足", "账号余额不足", "上游账户余额不足", "用户余额不足", "额度不足", "用户额度不足", "账户额度不足", "配额不足");
    private static final Set<String> CONTENT_MESSAGES = Set.of("content policy violation", "content rejected by moderation", "content moderation failed", "content blocked by safety filters", "内容审核失败", "内容审核未通过", "内容未通过审核", "内容被拒绝", "内容违反安全策略", "不符合内容安全策略");
    // 只匹配完整、受限的上游分组拒绝句，不做“含无可用/过载字样”之类模糊判断。
    private static final Pattern NO_GROUP_MESSAGE = Pattern.compile("^当前分组[^\\r\\n]{1,100}下(?:对于模型[^\\r\\n]{1,160})?无可用(?:渠道|分组|账号)(?:[（(][^\\r\\n()（）]{1,80}[）)])?[。.!]?$");
    private static final Pattern NO_MODEL_CHANNEL_MESSAGE = Pattern.compile("^no available (?:channel|group|account)s? for (?:the )?model(?:[: ]+[a-z0-9_.:/@-]{1,160}| '[a-z0-9_.:/@-]{1,160}')?[.!]?$");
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
        String explicit=explicitTaskId(body);
        if (explicit!=null) return explicit;
        for (String field : List.of("task_id", "taskId", "id")) {
            for (JsonNode node : List.of(body, body.path("data"), body.path("data").path("data"),body.path("output"),body.path("task"),body.path("job"))) {
                JsonNode id = node.path(field);
                if (id.isString() && validTaskId(id.asString())) return id.asString();
            }
        }
        return null;
    }

    private static String explicitTaskId(JsonNode node) {
        if (node.isObject()) for (String field:List.of("task_id","taskId","job_id","jobId","task","job")) {
            var id=node.path(field);
            if (id.isString() && validTaskId(id.asString())) return id.asString();
        }
        for (JsonNode child:node) {
            String found=explicitTaskId(child);
            if (found!=null) return found;
        }
        return null;
    }

    static boolean validTaskId(String value) { return value != null && value.matches("[A-Za-z0-9_-]{1,200}"); }

    static boolean transientStatus(int status) { return status < 0 || status == 408 || status == 429 || status >= 500; }

    static void checkSubmission(String protocol, int httpStatus, JsonNode body) {
        String status = status(body);
        // 网关的 5xx status=error/failure 并不证明生成任务失败，不能因此释放或重建。
        boolean failed = FAILED.contains(status) && (httpStatus < 500 || !Set.of("error", "failure").contains(status));
        RejectedException business = businessRejection(body);
        // This exact image-gateway response is a complete pre-admission refusal.
        // Generic 5xx/rate-limit text, a substring match, or any admission/result
        // evidence below must never authorize another POST.
        if ((business == null || "PROVIDER_UNAVAILABLE".equals(business.errorCode()))
                && "openai-image".equals(protocol) && httpStatus == 503 && compatibleAccountsUnavailable(body))
            business = new RejectedException(IMAGE_ADMISSION_UNAVAILABLE,
                    "上游暂时没有可用生成账号，本次请求明确未受理", true);
        boolean error = hasError(body) || business != null;
        // ov/SC 的容量码来自老马自身网关，不是当前三种供应商协议的“未受理”合同。
        // 已知任务/结果优先保留；其余未证明的429（包括普通rate_limit）不能释放为确定未提交。
        if (httpStatus==429 && (hasAdmissionEvidence(body) || business==null || "PROVIDER_UNAVAILABLE".equals(business.errorCode())))
            throw unknown("供应商返回429，是否受理尚未明确，保留原请求核实",body);
        if ((failed || error || httpStatus >= 400) && hasLiveOrResultEvidence(body)) {
            throw unknown("供应商响应同时包含受理或结果信息，需按原记录核实，不能重新提交", body);
        }
        if (business != null) {
            if (hasAdmissionEvidence(body)) throw unknown("供应商拒绝信息与任务受理信息冲突，需按原任务核实", body);
            throw business;
        }
        if (failed) throw rejection(body, status, "供应商已明确返回生成失败", false);
        if (httpStatus >= 400 && hasAdmissionEvidence(body)) {
            throw unknown("供应商异常响应包含任务受理信息，需按原任务核实", body);
        }
        // 408 表示创建响应超时，无法证明请求未进入上游；不自动重交。
        if (httpStatus == 408) throw unknown("提交响应超时，无法确认供应商是否已受理", body);
        if (httpStatus >= 500) throw new MediaSubmissionException(httpStatus, body);
        if (httpStatus >= 400) {
            String category = httpStatus == 429 ? "PROVIDER_UNAVAILABLE" : "PROVIDER_REJECTED";
            throw new RejectedException(category, "供应商拒绝请求（HTTP " + httpStatus + "）：" + errorText(body, httpStatus));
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
        RejectedException business = businessRejection(body);
        if (business != null && "CONTENT_REJECTED".equals(business.errorCode()) && !hasLiveOrResultEvidence(body)) {
            return new Poll("FAILED", null, "生成内容未通过上游审核，请调整内容后重试", "CONTENT_REJECTED");
        }
        if (hasError(body) && TRANSIENT_QUERY_CODES.contains(errorCode(body))) {
            return new Poll("RUNNING", null, "上游查询暂时不可用，将按原任务自动重试");
        }
        return null;
    }

    private static RejectedException rejection(JsonNode body, String status, String prefix, boolean retryable) {
        RejectedException business = businessRejection(body);
        if (business != null) return business;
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

    private static boolean compatibleAccountsUnavailable(JsonNode body) {
        for (JsonNode node : List.of(result(body), body, body.path("data").path(0))) {
            JsonNode error = node.path("error");
            for (String raw : List.of(error.isString() ? error.asString() : text(error, "message"), text(node, "message"))) {
                String message = raw.strip().toLowerCase(Locale.ROOT);
                if (message.equals("no available compatible accounts") || message.equals("no available compatible accounts.")) return true;
            }
        }
        return false;
    }

    private static RejectedException businessRejection(JsonNode body) {
        for (JsonNode node : List.of(result(body), body, body.path("data").path(0))) {
            JsonNode error = node.path("error");
            for (JsonNode fields : List.of(error, node)) {
                for (String name : List.of("code", "type")) {
                    String code = text(fields, name).toLowerCase(Locale.ROOT);
                    if (CONTENT_CODES.contains(code)) return rejected("CONTENT_REJECTED", "生成内容未通过上游审核");
                    if (BALANCE_CODES.contains(code)) return rejected("PROVIDER_REJECTED", "上游账户余额或额度不足");
                    if (NO_ACCOUNT_CODES.contains(code)) return rejected("PROVIDER_UNAVAILABLE", "上游没有可用生成账号");
                    if (NO_GROUP_CODES.contains(code)) return rejected("PROVIDER_UNAVAILABLE", "上游没有可用分组或渠道");
                    if (OVERLOAD_CODES.contains(code)) return rejected("PROVIDER_UNAVAILABLE", "上游模型当前过载");
                    if (RATE_LIMIT_CODES.contains(code)) return rejected("PROVIDER_UNAVAILABLE", "上游请求频率或容量受限");
                }
            }
            for (String raw : List.of(error.isString() ? error.asString() : text(error, "message"), text(node, "message"))) {
                String message = raw.toLowerCase(Locale.ROOT);
                if (message.endsWith(".") || message.endsWith("。") || message.endsWith("!")) message = message.substring(0, message.length() - 1);
                if (CONTENT_MESSAGES.contains(message)) return rejected("CONTENT_REJECTED", "生成内容未通过上游审核");
                if (BALANCE_MESSAGES.contains(message)) return rejected("PROVIDER_REJECTED", "上游账户余额或额度不足");
                if (NO_ACCOUNT_MESSAGES.contains(message)) return rejected("PROVIDER_UNAVAILABLE", "上游没有可用生成账号");
                if (NO_GROUP_MESSAGES.contains(message) || NO_GROUP_MESSAGE.matcher(message).matches() || NO_MODEL_CHANNEL_MESSAGE.matcher(message).matches()) {
                    return rejected("PROVIDER_UNAVAILABLE", "上游没有可用分组或渠道");
                }
                if (OVERLOAD_MESSAGES.contains(message)) return rejected("PROVIDER_UNAVAILABLE", "上游模型当前过载");
            }
        }
        return null;
    }

    private static RejectedException rejected(String code, String reason) { return new RejectedException(code, reason + "，本次生成已停止"); }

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
            for (String field : List.of("task_id", "taskId", "job_id", "jobId", "id", "task", "created_at", "created", "progress")) {
                if (present(node.path(field))) return true;
            }
            JsonNode status = node.path("status");
            if (present(status) && !FAILED.contains(text(node, "status").toLowerCase(Locale.ROOT))) return true;
        }
        if (hasResultEvidence(node)) return true;
        for (JsonNode child : node) if (hasAdmissionEvidence(child)) return true;
        return false;
    }

    private static boolean present(JsonNode value) { return !value.isMissingNode() && !value.isNull() && (!value.isString() || !value.asString().isBlank()); }
}
