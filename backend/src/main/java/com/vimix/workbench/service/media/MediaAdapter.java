package com.vimix.workbench.service.media;

import com.vimix.modelcfg.model.ModelRows.ModelRow;
import java.nio.file.Path;
import java.util.List;

/**
 * 图片／视频供应商适配边界：素材上传、提交、查询、结果提取、错误与用量。
 * 同协议可复用；参数或任务机制不同的供应商新增实现，不宣称“填 URL 即兼容”。
 */
public interface MediaAdapter {

    enum Kind { IMAGE, VIDEO, SPEECH }

    /**
     * inputImage / inputVideo 为受控本地文件；prompt 为方案中用户可编辑的提示词。
     * referenceImages 为保持外观用的参考图（本镜绑定的人物／商品资料多角度图）：图像编辑时与 inputImage 一起作为编辑输入，
     * 视频时作为参考图（不是首帧）；供应商不支持时明确拒绝，不得忽略。
     */
    record Input(ModelRow model, Kind kind, String prompt, int durationMs, Path inputImage, Path inputVideo,
            List<Path> referenceImages, String aspectRatio, Path workDir, String executionJson) {

        public Input {
            referenceImages = referenceImages == null ? List.of() : List.copyOf(referenceImages);
        }
        public Input(ModelRow model,Kind kind,String prompt,int durationMs,Path inputImage,Path inputVideo,
                List<Path> referenceImages,String aspectRatio,Path workDir) {
            this(model,kind,prompt,durationMs,inputImage,inputVideo,referenceImages,aspectRatio,workDir,null);
        }

        public Input(ModelRow model, Kind kind, String prompt, int durationMs, Path inputImage, Path inputVideo,
                String aspectRatio, Path workDir) {
            this(model, kind, prompt, durationMs, inputImage, inputVideo, List.of(), aspectRatio, workDir);
        }
    }

    /** 同步完成时 resultFile 非空；异步时返回 providerTaskId 待查询。 */
    record Submission(String providerTaskId, Path resultFile) {
    }

    /** status: RUNNING / SUCCEEDED / FAILED / UNKNOWN */
    record Poll(String status, Path resultFile, String error, String errorCode) {
        public Poll(String status, Path resultFile, String error) {
            this(status, resultFile, error, null);
        }
    }

    /** 原始提交响应证据只供核实；Retry-After 本身不代表请求未受理或允许重 POST。 */
    record SubmissionEvidence(int statusCode,String rawBody,String retryAfter) { }

    /** 有明确拒绝或失败终态的请求；只有可证明未受理时才允许再次创建。 */
    class RejectedException extends RuntimeException {
        private final String errorCode;
        private final boolean retryable;
        private final SubmissionEvidence submissionEvidence;

        public RejectedException(String errorCode, String message) {
            this(errorCode, message, false);
        }

        public RejectedException(String errorCode, String message, boolean retryable) {
            this(errorCode,message,retryable,null);
        }

        public RejectedException(String errorCode,String message,boolean retryable,SubmissionEvidence submissionEvidence) {
            super(message);
            this.errorCode = errorCode;
            this.retryable = retryable;
            this.submissionEvidence=submissionEvidence;
        }

        public String errorCode() { return errorCode; }

        public boolean retryable() { return retryable; }
        public SubmissionEvidence submissionEvidence() { return submissionEvidence; }
    }

    /**
     * 请求可能已被供应商受理但结果未知（例如提交超时、响应中断）：不得按失败处理或重新提交，
     * 由调用方记为 UNKNOWN 并保留该单位预占进入对账。providerTaskId 已知时一并带出。
     */
    class UnknownResultException extends RuntimeException {
        private final String providerTaskId;
        private final String errorCode;
        private final SubmissionEvidence submissionEvidence;

        public UnknownResultException(String message, String providerTaskId) {
            this(message, providerTaskId, "RESULT_UNKNOWN");
        }

        public UnknownResultException(String message, String providerTaskId, String errorCode) {
            this(message,providerTaskId,errorCode,null);
        }

        public UnknownResultException(String message,String providerTaskId,String errorCode,SubmissionEvidence submissionEvidence) {
            super(message);
            this.providerTaskId = providerTaskId;
            this.errorCode = errorCode;
            this.submissionEvidence=submissionEvidence;
        }

        public String providerTaskId() {
            return providerTaskId;
        }

        public String errorCode() { return errorCode; }
        public SubmissionEvidence submissionEvidence() { return submissionEvidence; }
    }

    boolean supports(ModelRow model);

    Submission submit(Input input);

    Poll poll(Input input, String providerTaskId);

    /** 供应商自带水印按原结果保留；平台不添加任何水印。 */
    default boolean supportsCancel() {
        return false;
    }
}
