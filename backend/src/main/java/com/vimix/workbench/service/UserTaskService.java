package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisPreparationError;
import com.vimix.analysis.model.AnalysisExecutionError;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import com.vimix.workbench.model.UserTaskModels.UserTaskView;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.model.UserTaskModels.UserTaskActivity;
import com.vimix.workbench.model.UserTaskModels.UserTaskStepView;
import com.vimix.workbench.model.UserTaskModels.UserTaskStepRow;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** 全部本人业务任务的分页列表；步骤名称和故障说明来自受控中文映射。 */
@Service
public class UserTaskService {
    private static final Set<String> STATUSES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "UNKNOWN",
            "CANCEL_REQUESTED", "CANCELLED", "PARTIAL");
    private static final Set<String> TYPES = Set.of("ANALYSIS", "DISTILL", "CHAT", "GENERATE", "REDO_SHOT", "COMPOSE", "SPEECH", "VIDEO_REVIEW", "STUDIO");
    private static final Pattern RECOVERING = Pattern.compile("模型连接暂时中断，正在自动重连（第 ([1-9]|1[0-9]|20)/([1-9]|1[0-9]|20) 次）");
    private static final Pattern RECOVERED = Pattern.compile("模型连接已恢复，继续执行（已自动重连 ([1-9]|1[0-9]|20) 次）");
    private final UserTaskMapper mapper;

    public UserTaskService(UserTaskMapper mapper) { this.mapper = mapper; }

    public PageResult<UserTaskView> list(long userId, String status, String type, int page, int pageSize) {
        return list(userId, new TaskListQuery(status, type, null, null, null, null), page, pageSize);
    }

    public PageResult<UserTaskView> list(long userId, TaskListQuery query, int page, int pageSize) {
        TaskListQuery filtered = validate(query);
        int current = Math.max(1, page);
        int size = PageResult.clampSize(pageSize);
        var rows = mapper.listFiltered(userId, filtered, size, (long) (current - 1) * size);
        return new PageResult<>(rows.stream().map(this::view).toList(),
                mapper.countFiltered(userId, filtered), current, size);
    }

    public UserTaskActivity activity(long userId, long taskId) {
        UserTaskRow row = mapper.findOwned(userId, taskId).orElseThrow(BusinessException::notFound);
        var content = mapper.stepContentsOwned(userId,taskId).stream()
                .filter(item -> item.summary()!=null && !item.summary().isBlank())
                .collect(java.util.stream.Collectors.toMap(item->item.stepId(),item->item.summary()));
        var steps = mapper.stepsOwned(userId, taskId).stream().map(step -> new UserTaskStepView(step.id(), step.stepNo(),
                step.stepType(), step.status(), (content.containsKey(step.id()) ? content.get(step.id()) + " · " : "") + switch (step.status()) {
                    case "QUEUED" -> "等待执行";
                    case "SUCCEEDED" -> "已完成";
                    case "FAILED" -> "执行失败";
                    case "UNKNOWN" -> "结果待确认";
                    case "CANCEL_REQUESTED" -> "正在取消";
                    case "CANCELLED" -> "已取消";
                    case "PARTIAL" -> "部分完成";
                    default -> stepName(step.stepType());
                }, stepError(row.taskType(), step),
                step.startedAt(), step.finishedAt())).toList();
        return new UserTaskActivity(view(row), steps, safeErrorCode(row.errorCode()));
    }

    /** 仅删除用户任务列表记录；执行、报告及计费历史保持独立生命周期。 */
    public void delete(long userId, long taskId) {
        if (mapper.deleteRemovableEntry(userId, taskId) == 1) return;
        mapper.findOwned(userId, taskId).orElseThrow(BusinessException::notFound);
        throw new BusinessException(ErrorCode.CONFLICT, "任务尚未结束，暂时不能删除，请等待任务结束后再试");
    }

    private static TaskListQuery validate(TaskListQuery query) {
        String keyword = query.keyword() == null || query.keyword().isBlank() ? null : query.keyword().trim();
        if (query.keyword() != null && query.keyword().length() > 200) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "任务关键词最多 200 个字符");
        }
        if (query.creatorId() != null && query.creatorId() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "博主筛选条件不正确");
        }
        Instant from = query.createdFrom(), to = query.createdTo();
        Instant minimum = Instant.parse("1000-01-01T00:00:00Z");
        Instant maximum = Instant.parse("9999-12-31T23:59:59.999Z");
        if (from != null && (from.isBefore(minimum) || from.isAfter(maximum))
                || to != null && (to.isBefore(minimum) || to.isAfter(maximum))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "任务时间超出可查询范围");
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开始时间必须早于结束时间");
        }
        return new TaskListQuery(filter(query.status(), STATUSES), filter(query.type(), TYPES), keyword,
                query.creatorId(), from, to);
    }

    private static String filter(String value, Set<String> allowed) {
        if (value == null || value.isBlank()) return null;
        if (!allowed.contains(value)) throw new BusinessException(ErrorCode.BAD_REQUEST, "任务筛选条件不正确");
        return value;
    }

    private UserTaskView view(UserTaskRow row) {
        String name = typeName(row.taskType());
        String title = row.title() == null || row.title().isBlank() ? name + " #" + row.id() : row.title();
        String delivery=MediaDeliveryProgress.message(row.stepType(),row.status(),row.errorCode());
        return new UserTaskView(row.id(), row.taskType(), row.status(), title, progress(row), row.progressDone(),
                row.progressTotal(), delivery==null ? error(row.taskType(), row.status(), row.errorCode(), row.internalErrorMessage()) : delivery,
                row.referenceVideoId(), row.projectId(), row.createdAt(), row.updatedAt(), row.creatorId(),
                row.creatorName(), row.inputTokens(), row.outputTokens(), row.canCancel(), row.analysisId(), row.hasConversation(), safeErrorCode(row.errorCode()));
    }

    private static String progress(UserTaskRow row) {
        String delivery=MediaDeliveryProgress.progress(row.stepType(),row.status(),row.errorCode());
        if (delivery!=null) return delivery;
        if ("RUNNING".equals(row.status())) {
            String controlled = recoveryProgress(row.unitProgressText());
            if (controlled != null) return controlled;
        }
        return switch (row.status()) {
            case "QUEUED" -> "已接收，等待执行";
            case "SUCCEEDED" -> "已完成";
            case "FAILED" -> "执行失败";
            case "CANCELLED" -> "已取消";
            case "CANCEL_REQUESTED" -> "正在取消";
            case "UNKNOWN" -> "结果待确认，请勿重复提交";
            case "PARTIAL" -> "部分完成";
            default -> row.stepType() == null ? switch (row.taskType()) {
                case "CHAT" -> "正在准备资料或生成回复";
                case "STUDIO" -> "正在识别剧本或生成分镜";
                case "ANALYSIS" -> "正在分析视频";
                case "DISTILL" -> "正在提炼规则";
                default -> "正在执行";
            } : stepName(row.stepType());
        };
    }

    private static String recoveryProgress(String text) {
        if (text == null) return null;
        if (RECOVERED.matcher(text).matches()) return text;
        var scheduled = RECOVERING.matcher(text);
        return scheduled.matches() && Integer.parseInt(scheduled.group(1)) <= Integer.parseInt(scheduled.group(2))
                ? text : null;
    }

    private static String stepError(String taskType, UserTaskStepRow step) {
        String delivery=MediaDeliveryProgress.message(step.stepType(),step.status(),step.errorCode());
        if (delivery!=null) return delivery;
        if ("UNKNOWN".equals(step.status()) && Set.of("IMAGE", "VIDEO", "SPEECH").contains(step.stepType())
                && !step.providerTaskRecorded()) {
            return "未取得上游任务号，正在核实；超过期限未交付将自动结束并释放积分";
        }
        return error(taskType, step.status(), step.errorCode(), step.internalErrorMessage());
    }

    private static String stepName(String type) {
        return switch (type) {
            case "MEDIA_FETCH" -> "正在获取视频媒体";
            case "MODEL_START" -> "正在启动文本模型";
            case "ANALYSIS" -> "正在提取视听证据并分析";
            case "DISTILL" -> "正在提炼并保存创作规则";
            case "IMAGE" -> "正在生成图片";
            case "VIDEO" -> "正在生成视频";
            case "COMPOSE" -> "正在合成视频";
            case "SPEECH" -> "正在生成口播配音";
            case "VIDEO_REVIEW" -> "正在验收视频内容";
            default -> "正在执行";
        };
    }

    private static String error(String taskType, String status, String code, String internalDetail) {
        if (!Set.of("FAILED", "UNKNOWN", "PARTIAL").contains(status)) return null;
        if (code == null) return "UNKNOWN".equals(status) ? "结果待确认，请勿重复提交" : "任务未完成，请查看相关内容后重试";
        String execution = AnalysisExecutionError.taskMessage(taskType, code, internalDetail);
        if (execution != null) return execution;
        var textFailure=com.vimix.agent.model.TextModelFailure.from(code);
        if(textFailure!=null)return textFailure.message();
        return switch (code) {
            case "RESULT_DOWNLOAD_PENDING", "RESULT_DOWNLOAD_FAILED" -> MediaDeliveryProgress.message("VIDEO",status,code);
            case "VIDEO_QUALITY_BLOCKED" -> "内容验收未通过或证据不足，后续生成已暂停；已交付文件保留，请在原会话查看验收意见";
            case "AUDIO_TIMING_BLOCKED" -> "配音时长不适合当前镜头，已保留完整音频并暂停后续生成；请调整镜头时长或配音语速后保存新方案";
            case "CONTENT_REJECTED" -> "上游内容审核未通过，本次未交付，未扣积分；请调整素材或描述后重试";
            case "PROVIDER_REJECTED" -> "上游拒绝了本次生成，未交付单位未扣积分";
            case "PROVIDER_UNAVAILABLE" -> "上游暂时不可用，有限重试后仍未受理，未扣积分";
            case "MEDIA_UPSTREAM_UNAVAILABLE" -> "上游没有可用生成账号，同一单位有限重试后仍未受理；未交付、未扣生成积分，可稍后手动重试";
            case "MEDIA_RECONCILIATION_EXPIRED" -> "超过核实期限仍未交付，已自动结束并释放未交付单位的积分";
            case "MEDIA_NOT_SUBMITTED" -> "执行已中断，本单位尚未提交，未扣积分";
            case "PREPARATION_INTERRUPTED" -> "服务重启中断了准备过程，文字模型未启动，已释放文字预算，请重新提交";
            case "UNIT_STALE" -> "模型结果暂未确认，正在等待原任务结果，请勿重复提交";
            case "UNIT_START_UNKNOWN", "STUDIO_START_UNKNOWN" -> "正在核实原文字请求，已收到内容和授权记录保留";
            case "STUDIO_RESULT_INVALID" -> "模型结果未通过结构或原文校验，原草稿保留，可返回创作工坊查看";
            case "STUDIO_MODEL_FAILED" -> "本轮文字任务未完成，原草稿和已收到内容保留";
            case "STUDIO_MODEL_TIMEOUT" -> "模型响应超时，原草稿保留，可稍后继续";
            case "WAITING_STOPPED" -> "已结束原结果等待，已有内容保留；原用量记录继续保留，可重新授权继续";
            default -> "UNKNOWN".equals(status) ? "结果待确认，请勿重复提交" : knownError(code);
        };
    }

    private static String safeErrorCode(String code) {
        if (code == null) return null;
        if (Set.of("PREPARATION_INTERRUPTED", "PREPARATION_CANCELLED", "UNIT_STALE", "UNIT_START_UNKNOWN", "UNIT_FAILED", "UNIT_INTERRUPTED",
                "UNIT_CANCELLED", "WAITING_STOPPED", "PLAN_NOT_SAVED", "OUTLINE_NOT_SAVED", "CHAT_PREPARATION_FAILED",
                "STUDIO_MODEL_FAILED", "STUDIO_MODEL_TIMEOUT", "STUDIO_NOT_STARTED", "STUDIO_START_UNKNOWN", "STUDIO_RESULT_INVALID", "RUNNER_ERROR", "GENERATION_FAILED",
                "COMPOSE_FAILED", "PLAN_CHANGED", "ADAPTER_MISSING", "RESULT_UNKNOWN", "RESULT_DOWNLOAD_PENDING", "RESULT_DOWNLOAD_FAILED", "CONTENT_REJECTED",
                "PROVIDER_REJECTED", "PROVIDER_UNAVAILABLE", "MEDIA_UPSTREAM_UNAVAILABLE", "MEDIA_RECONCILIATION_EXPIRED", "MEDIA_NOT_SUBMITTED", "VIDEO_QUALITY_BLOCKED", "AUDIO_TIMING_BLOCKED").contains(code)) return code;
        if (AnalysisPreparationError.messageForCode(code) != null) return code;
        try { return AnalysisExecutionError.valueOf(code).name(); }
        catch (IllegalArgumentException ignored) { /* 检查业务错误白名单。 */ }
        try { return ErrorCode.valueOf(code).name(); }
        catch (IllegalArgumentException ignored) { return "TASK_FAILED"; }
    }

    private static String knownError(String code) {
        String preparation = AnalysisPreparationError.messageForCode(code);
        if (preparation != null) return preparation;
        try { return ErrorCode.valueOf(code).defaultMessage(); }
        catch (IllegalArgumentException ignored) { return "任务执行失败，请稍后重试"; }
    }

    private static String typeName(String type) {
        return switch (type) {
            case "ANALYSIS" -> "视频分析";
            case "DISTILL" -> "规则提炼";
            case "CHAT" -> "文字对话";
            case "STUDIO" -> "创作工坊文字任务";
            case "GENERATE" -> "生成素材";
            case "REDO_SHOT" -> "重新生成镜头";
            case "COMPOSE" -> "视频合成";
            case "SPEECH" -> "口播配音";
            case "VIDEO_REVIEW" -> "视频内容验收";
            default -> "任务";
        };
    }
}
