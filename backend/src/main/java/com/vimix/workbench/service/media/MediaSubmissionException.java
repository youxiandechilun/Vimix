package com.vimix.workbench.service.media;

import com.vimix.workbench.service.media.MediaAdapter.UnknownResultException;
import com.vimix.workbench.service.media.MediaAdapter.SubmissionEvidence;
import tools.jackson.databind.JsonNode;

/** 非成功提交响应仍默认待核实；适配器可按已知协议识别明确的受理前拒绝。 */
final class MediaSubmissionException extends UnknownResultException {
    private final int statusCode;
    private final JsonNode body;

    MediaSubmissionException(int statusCode, JsonNode body) {
        super("供应商服务异常（HTTP " + statusCode + "）：" + MediaHttp.errorText(body, statusCode), MediaResponses.taskId(body));
        this.statusCode = statusCode;
        this.body = body;
    }

    MediaSubmissionException(int statusCode,JsonNode body,SubmissionEvidence evidence,UnknownResultException source) {
        super(source.getMessage(),source.providerTaskId()==null ? MediaResponses.taskId(body) : source.providerTaskId(),source.errorCode(),evidence);
        this.statusCode=statusCode;this.body=body;initCause(source);
    }

    int statusCode() { return statusCode; }

    JsonNode body() { return body; }

}
