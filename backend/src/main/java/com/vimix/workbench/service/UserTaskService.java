package com.vimix.workbench.service;

import com.vimix.analysis.model.AnalysisPreparationError;
import com.vimix.analysis.model.AnalysisExecutionError;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import com.vimix.workbench.model.UserTaskModels.UserTaskView;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 全部本人业务任务的分页列表；步骤名称和故障说明来自受控中文映射。 */
@Service
public class UserTaskService {
    private static final Set<String> STATUSES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "UNKNOWN",
            "CANCEL_REQUESTED", "CANCELLED", "PARTIAL");
    private static final Set<String> TYPES = Set.of("ANALYSIS", "DISTILL", "CHAT", "GENERATE", "REDO_SHOT", "COMPOSE");
    private final UserTaskMapper mapper;

    public UserTaskService(UserTaskMapper mapper) { this.mapper = mapper; }

    public PageResult<UserTaskView> list(long userId, String status, String type, int page, int pageSize) {
        String filteredStatus = filter(status, STATUSES);
        String filteredType = filter(type, TYPES);
        int current = Math.max(1, page);
        int size = PageResult.clampSize(pageSize);
        var rows = mapper.list(userId, filteredStatus, filteredType, size, (long) (current - 1) * size);
        return new PageResult<>(rows.stream().map(this::view).toList(),
                mapper.count(userId, filteredStatus, filteredType), current, size);
    }

    private static String filter(String value, Set<String> allowed) {
        if (value == null || value.isBlank()) return null;
        if (!allowed.contains(value)) throw new BusinessException(ErrorCode.BAD_REQUEST, "任务筛选条件不正确");
        return value;
    }

    private UserTaskView view(UserTaskRow row) {
        String name = typeName(row.taskType());
        String title = row.title() == null || row.title().isBlank() ? name + " #" + row.id() : row.title();
        return new UserTaskView(row.id(), row.taskType(), row.status(), title, progress(row), row.progressDone(),
                row.progressTotal(), error(row), row.referenceVideoId(), row.projectId(), row.createdAt(), row.updatedAt());
    }

    private static String progress(UserTaskRow row) {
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
                case "ANALYSIS" -> "正在分析视频";
                case "DISTILL" -> "正在提炼规则";
                default -> "正在执行";
            } : stepName(row.stepType());
        };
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
            default -> "正在执行";
        };
    }

    private static String error(UserTaskRow row) {
        if (!Set.of("FAILED", "UNKNOWN", "PARTIAL").contains(row.status())) return null;
        if (row.errorCode() == null) return "任务未完成，请查看相关内容后重试";
        String execution = AnalysisExecutionError.taskMessage(row.taskType(), row.errorCode(), row.internalErrorMessage());
        if (execution != null) return execution;
        return switch (row.errorCode()) {
            case "PREPARATION_INTERRUPTED" -> "服务重启中断了准备过程，文字模型未启动，已释放文字预算，请重新提交";
            case "UNIT_STALE" -> "模型结果暂未确认，正在等待原任务结果，请勿重复提交";
            default -> knownError(row.errorCode());
        };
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
            case "GENERATE" -> "生成素材";
            case "REDO_SHOT" -> "重新生成镜头";
            case "COMPOSE" -> "视频合成";
            default -> "任务";
        };
    }
}
