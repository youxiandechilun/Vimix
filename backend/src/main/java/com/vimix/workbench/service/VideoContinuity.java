package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 报价前检查可执行的场景链；不能依靠换首帧隐式补足人物的移动。 */
final class VideoContinuity {
    private VideoContinuity() { }
    static List<String> blockers(List<ShotRow> shots) {
        List<String> result = new ArrayList<>();
        VideoExecution previous = null;
        for (ShotRow shot : shots.stream().sorted(Comparator.comparingInt(ShotRow::shotNo)).toList()) {
            var execution = VideoExecution.read(shot.executionJson());
            if (execution != null && execution.continuity() != null) {
                try { execution.continuity().validate(execution.motionRequired()); }
                catch (BusinessException invalid) { result.add("镜头 " + shot.shotNo() + "：" + invalid.getMessage()); }
                var link = execution.continuity();
                if (previous != null && previous.continuity() != null && !"CUT".equals(link.type())
                        && previous.endScene() != null && link.fromScene() != null
                        && !previous.endScene().strip().equals(link.fromScene().strip())) {
                    result.add("镜头 " + shot.shotNo() + " 的起点「" + link.fromScene() + "」未承接前镜终点「"
                            + previous.endScene() + "」，请补充行进过程或明确切镜依据");
                }
            }
            previous = execution;
        }
        return result;
    }
}
