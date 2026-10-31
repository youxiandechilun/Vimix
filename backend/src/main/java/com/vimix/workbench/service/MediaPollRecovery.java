package com.vimix.workbench.service;

import com.vimix.workbench.service.media.MediaAdapter;
import java.util.Objects;

/** Bounded retries of a known provider job's read-only query; never resubmits generation. */
final class MediaPollRecovery {
    private final String providerTaskId;
    private int consecutiveFailures;

    MediaPollRecovery(String providerTaskId) {
        if (providerTaskId == null || providerTaskId.isBlank()) throw new IllegalArgumentException("缺少原供应商任务");
        this.providerTaskId = providerTaskId;
    }

    MediaAdapter.Poll poll(MediaAdapter adapter, MediaAdapter.Input input) {
        try {
            var result = adapter.poll(input, providerTaskId);
            consecutiveFailures = 0;
            return result;
        } catch (MediaAdapter.UnknownResultException temporary) {
            if (temporary.providerTaskId() != null && !Objects.equals(providerTaskId, temporary.providerTaskId())) throw temporary;
            if (!retry()) throw temporary;
            return waiting();
        } catch (MediaAdapter.RejectedException temporary) {
            if (!temporary.retryable() || !retry()) throw temporary;
            return waiting();
        }
    }

    private boolean retry() { return !Thread.currentThread().isInterrupted() && ++consecutiveFailures <= 3; }
    private MediaAdapter.Poll waiting() {
        return new MediaAdapter.Poll("RUNNING", null, "查询暂时中断，正在自动核实原视频任务（第 "
                + consecutiveFailures + "/3 次）", "AUTO_QUERY_RECOVERY");
    }
}
