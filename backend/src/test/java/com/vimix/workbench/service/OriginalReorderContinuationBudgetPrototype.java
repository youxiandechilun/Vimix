package com.vimix.workbench.service;

import com.vimix.credit.model.CreditModels;
import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import java.util.HashSet;
import java.util.List;

/** Review prototype only: deliberately outside production sources and not wired to a paid operation. */
final class OriginalReorderContinuationBudgetPrototype {
    record Parent(long taskId, long userId, long projectId, String taskStatus, int attempt, Long parentTaskId,
            boolean hasRawReply, AuthorizationRow authorization, List<AllocationRow> allocations) { }
    record Budget(long initialCapMicro, long firstSettledMicro, long remainingMicro, String clientRequestId,
            String authorizationKey) { }

    static Budget derive(Parent parent) {
        var auth = parent.authorization();
        if (parent.taskId() < 1 || parent.projectId() < 1 || parent.userId() < 1 || parent.attempt() != 1
                || parent.parentTaskId() != null || !"SUCCEEDED".equals(parent.taskStatus()) || !parent.hasRawReply()
                || auth == null || auth.userId() != parent.userId() || auth.projectId() == null || auth.projectId() != parent.projectId()
                || !"STUDIO".equals(auth.purpose()) || auth.isDev() || auth.maxMicro() < CreditModels.MICRO
                || auth.maxMicro() > 500 * CreditModels.MICRO || auth.maxMicro() % CreditModels.MICRO != 0
                || auth.mediaUnits() != 0 || auth.mediaUnitPriceMicro() != 0 || auth.settledMediaMicro() != 0
                || auth.settledTextMicro() < 0 || auth.settledTextMicro() > auth.maxMicro()
                || !("SETTLED".equals(auth.status()) && auth.settledTextMicro() > 0
                    || "RELEASED".equals(auth.status()) && auth.settledTextMicro() == 0))
            throw new IllegalArgumentException("Parent must be the first successful, closed text-only original reorder");
        long reserved = 0, settled = 0, released = 0;
        var ids = new HashSet<Long>(); var batches = new HashSet<Long>();
        if (parent.allocations() == null) throw new IllegalArgumentException("Missing allocation evidence");
        for (var allocation : parent.allocations()) {
            if (allocation.authorizationId() != auth.id() || allocation.reservedMicro() <= 0
                    || allocation.settledMicro() < 0 || allocation.releasedMicro() < 0
                    || allocation.settledMicro() > allocation.reservedMicro()
                    || allocation.releasedMicro() != allocation.reservedMicro() - allocation.settledMicro()
                    || !ids.add(allocation.id()) || !batches.add(allocation.batchId()))
                throw new IllegalArgumentException("Parent allocation is not fully and consistently closed");
            reserved = Math.addExact(reserved, allocation.reservedMicro());
            settled = Math.addExact(settled, allocation.settledMicro());
            released = Math.addExact(released, allocation.releasedMicro());
        }
        long remaining = auth.maxMicro() - auth.settledTextMicro();
        if (reserved != auth.maxMicro() || settled != auth.settledTextMicro() || released != remaining)
            throw new IllegalArgumentException("Parent settlement and released allocation totals disagree");
        String key = "original_reorder_2_" + parent.taskId();
        return new Budget(auth.maxMicro(), auth.settledTextMicro(), remaining, key, "studio:" + parent.projectId() + ":" + key);
    }
}
