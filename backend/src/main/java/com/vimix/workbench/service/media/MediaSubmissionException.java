package com.vimix.workbench.service.media;

import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 非成功提交响应仍默认待核实；适配器可按已知协议识别明确的受理前拒绝。 */
final class MediaSubmissionException extends UnknownResultException {
    private final int statusCode;
    private final JsonNode body;

    MediaSubmissionException(int statusCode, JsonNode body) {
        super("供应商服务异常（HTTP " + statusCode + "）：" + MediaHttp.errorText(body, statusCode), originalTaskId(body));
        this.statusCode = statusCode;
        this.body = body;
    }

    int statusCode() { return statusCode; }

    JsonNode body() { return body; }

    private static String originalTaskId(JsonNode body) {
        // 保留平铺及文档中的 data.data 包装，错误对象中的关联 ID 不作为供应商任务号。
        for (String field : List.of("task_id", "taskId", "id")) {
            for (JsonNode result : List.of(body, body.path("data"), body.path("data").path("data"))) {
                JsonNode value = result.path(field);
                if (value.isString() && value.asString().matches("[A-Za-z0-9_-]{1,200}")) return value.asString();
            }
        }
        return null;
    }
}
