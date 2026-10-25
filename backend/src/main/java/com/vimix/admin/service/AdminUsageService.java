package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminUsageMapper;
import com.vimix.admin.mapper.AdminUsageMapper.SummaryRow;
import com.vimix.admin.mapper.AdminUsageMapper.UsageStatsRow;
import com.vimix.admin.mapper.AdminUsageMapper.MediaStatsRow;
import com.vimix.admin.mapper.AdminUsageMapper.TaskRow;
import com.vimix.admin.model.AdminUsageModels.*;
import com.vimix.admin.model.AdminDateRange;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import java.util.Set;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 后台用户使用记录；只读已创建计费授权的模型调用，不混入没有计费授权的本地合成任务。 */
@Service
public class AdminUsageService {
    private static final Set<String> TYPES = Set.of("TEXT", "IMAGE", "VIDEO", "TRANSCRIPTION", "SPEECH", "OTHER");
    private static final Set<String> STATUSES = Set.of("RESERVED", "RUNNING", "AWAITING_USAGE", "PARTIALLY_SETTLED",
            "RECONCILING", "SETTLED", "RELEASED");
    private final AdminUsageMapper mapper;

    public AdminUsageService(AdminUsageMapper mapper) { this.mapper = mapper; }

    @Transactional(readOnly = true)
    public PageResult<Summary> search(AdminPrincipal admin, String type, String keyword, String status, int page, int pageSize) {
        return search(admin, type, keyword, status, page, pageSize, null, null);
    }

    @Transactional(readOnly = true)
    public PageResult<Summary> search(AdminPrincipal admin, String type, String keyword, String status, int page, int pageSize,
            LocalDate startDate, LocalDate endDate) {
        admin.require("credits");
        AdminDateRange range = AdminDateRange.of(startDate, endDate);
        String contentType = option(type, TYPES, "内容类型无效");
        String billingStatus = option(status, STATUSES, "使用状态无效");
        String searchText = keyword == null || keyword.isBlank() ? null : keyword.strip();
        if (searchText != null && searchText.length() > 100) throw new BusinessException(ErrorCode.BAD_REQUEST, "用户搜索内容过长");
        // LIKE 通配符按用户输入的普通字符匹配。
        if (searchText != null) searchText = searchText.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        int size = PageResult.clampSize(pageSize);
        int current = Math.max(page, 1);
        long offset = (long) (current - 1) * size;
        if (offset > Integer.MAX_VALUE) throw new BusinessException(ErrorCode.BAD_REQUEST, "页码超出允许范围");
        var raw = mapper.searchByDate(contentType, searchText, billingStatus, range.startInclusive(), range.endExclusive(), size, (int) offset);
        var ids = raw.stream().map(SummaryRow::id).toList();
        Map<Long, UsageStatsRow> usages = raw.isEmpty() ? Map.of() : mapper.usageStats(ids).stream()
                .collect(Collectors.toMap(UsageStatsRow::authorizationId, Function.identity()));
        Map<Long, MediaStatsRow> media = raw.isEmpty() ? Map.of() : mapper.mediaStats(ids).stream()
                .collect(Collectors.toMap(MediaStatsRow::authorizationId, Function.identity()));
        var rows = raw.stream().map(row -> summary(row, usages.get(row.id()), media.get(row.id()))).toList();
        return new PageResult<>(rows, mapper.countByDate(contentType, searchText, billingStatus, range.startInclusive(), range.endExclusive()), current, size);
    }

    @Transactional(readOnly = true)
    public Detail detail(AdminPrincipal admin, long id) {
        admin.require("credits");
        if (id <= 0) throw new BusinessException(ErrorCode.BAD_REQUEST, "使用记录编号无效");
        var row = mapper.find(id);
        if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND, "使用记录不存在");
        var usage = mapper.usageStats(List.of(id)).stream().findFirst().orElse(null);
        var mediaUsage = mapper.mediaStats(List.of(id)).stream().findFirst().orElse(null);
        var billing = new Billing(Long.toString(row.maxMicro()), Long.toString(row.settledTextMicro()),
                Long.toString(row.settledMediaMicro()), usage == null ? 0 : usage.pendingCalls(),
                mediaUsage == null ? 0 : mediaUsage.unknownMedia());
        var calls = mapper.calls(id).stream().map(c -> new Call(c.id(), c.businessRequestId(), c.providerRequestId(),
                c.modelCode(), c.inputTokens(), c.outputTokens(), c.cacheReadTokens(), c.cacheWriteTokens(),
                c.exactPoints() == null ? null : c.exactPoints().toPlainString(), c.integrity(), c.createdAt())).toList();
        var media = mapper.media(id).stream().map(m -> new Media(m.id(), m.modelCode(), m.status(), Long.toString(m.unitPriceMicro()))).toList();
        // 两路查询分别走授权反查索引；同一任务可能同时存在两种关联，按任务编号合并并排序。
        Map<Long, TaskRow> taskRows = new TreeMap<>();
        mapper.directTasks(id).forEach(task -> taskRows.put(task.id(), task));
        mapper.linkedTasks(id).forEach(task -> taskRows.putIfAbsent(task.id(), task));
        var tasks = taskRows.values().stream().map(t -> new Task(t.id(), t.taskType(), t.status(), t.errorCode(),
                t.errorMessage(), t.createdAt(), t.updatedAt())).toList();
        return new Detail(summary(row, usage, mediaUsage), billing, calls, media, tasks);
    }

    private Summary summary(SummaryRow row, UsageStatsRow usage, MediaStatsRow media) {
        return new Summary(row.id(), new User(row.userId(), row.nickname(), row.accountName()), row.contentType(),
                row.purpose(), row.modelName(), row.modelCode(), row.status(), usage == null ? 0 : usage.usageCalls(),
                usage == null ? null : usage.textTokens(), media == null ? 0 : media.delivered(), row.mediaTotal(),
                Long.toString(Math.addExact(row.settledTextMicro(), row.settledMediaMicro())),
                row.isDev(), row.createdAt());
    }

    private static String option(String value, Set<String> options, String message) {
        if (value == null || value.isBlank()) return null;
        String result = value.strip();
        if (!options.contains(result)) throw new BusinessException(ErrorCode.BAD_REQUEST, message);
        return result;
    }
}
