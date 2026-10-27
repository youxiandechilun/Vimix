package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import java.util.HashSet;
import java.util.List;

/** Uses only irreversible ledger settlement; it never grants or rounds additional credit. */
final class OriginalReorderContinuationBudgetPolicy {
    static final String KEY_PREFIX="original_reorder_2_";
    static final String CALIBRATION_KEY_PREFIX="original_calibration_2_";
    private OriginalReorderContinuationBudgetPolicy() { }
    static String requestKey(long parentTaskId) {
        return requestKey("ORIGINAL_STORYBOARD_REORDER",parentTaskId);
    }
    static String requestKey(String operation,long parentTaskId) {
        if(parentTaskId<1)throw invalid();
        return switch(operation) {
            case "ORIGINAL_STORYBOARD_REORDER" -> KEY_PREFIX+parentTaskId;
            case "ORIGINAL_STORYBOARD_CALIBRATION" -> CALIBRATION_KEY_PREFIX+parentTaskId;
            default -> throw invalid();
        };
    }
    static boolean reservedKey(String value) {
        return value!=null&&(value.startsWith(KEY_PREFIX)||value.startsWith(CALIBRATION_KEY_PREFIX));
    }
    static long remainingMicro(AuthorizationRow auth,List<AllocationRow> allocations) {
        if(auth==null||!"STUDIO".equals(auth.purpose())||auth.isDev()||auth.maxMicro()<CreditModels.MICRO
                ||auth.maxMicro()>500*CreditModels.MICRO||auth.maxMicro()%CreditModels.MICRO!=0
                ||auth.mediaUnits()!=0||auth.mediaUnitPriceMicro()!=0||auth.settledMediaMicro()!=0
                ||auth.settledTextMicro()<0||auth.settledTextMicro()>auth.maxMicro()
                ||!("SETTLED".equals(auth.status())&&auth.settledTextMicro()>0
                    ||"RELEASED".equals(auth.status())&&auth.settledTextMicro()==0)||allocations==null)throw invalid();
        long reserved=0,settled=0,released=0;
        var ids=new HashSet<Long>();var batches=new HashSet<Long>();
        try {
            for(var allocation:allocations) {
                if(allocation.authorizationId()!=auth.id()||allocation.reservedMicro()<=0||allocation.settledMicro()<0
                        ||allocation.releasedMicro()<0||allocation.settledMicro()>allocation.reservedMicro()
                        ||allocation.releasedMicro()!=allocation.reservedMicro()-allocation.settledMicro()
                        ||!ids.add(allocation.id())||!batches.add(allocation.batchId()))throw invalid();
                reserved=Math.addExact(reserved,allocation.reservedMicro());settled=Math.addExact(settled,allocation.settledMicro());
                released=Math.addExact(released,allocation.releasedMicro());
            }
        } catch(ArithmeticException overflow) { throw invalid(); }
        long remaining=auth.maxMicro()-auth.settledTextMicro();
        if(reserved!=auth.maxMicro()||settled!=auth.settledTextMicro()||released!=remaining)throw invalid();
        if(remaining==0)throw new BusinessException(ErrorCode.CREDIT_INSUFFICIENT,"首轮已用完本次总预算，原结果已保留");
        return remaining;
    }
    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.CONFLICT,"首轮授权尚未完整封账或账本不一致，请核实原任务后继续");
    }
}
