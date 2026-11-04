package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The authored film length is independent of a director segment or a model's clip limit. */
final class StudioTargetDuration {
    private static final String JS_WHITESPACE="\t\n\013\f\r \u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF";
    private StudioTargetDuration() { }

    static Double resolve(Map<String,Object> source) {
        if(source.get("settings") instanceof Map<?,?> settings) {
            Double explicit=settings.get("targetDurationSeconds")==null?null:seconds(settings.get("targetDurationSeconds"),3600,"目标成片总时长需为1至3600秒");
            if(settings.containsKey("targetDurationSourceScript")
                    && (!(settings.get("targetDurationSourceScript") instanceof String text)||text.length()>50000))
                throw new BusinessException(ErrorCode.BAD_REQUEST,"目标成片总时长的剧本来源无效");
            if(explicit!=null && (!settings.containsKey("targetDurationSourceScript")
                    || source.get("script") instanceof String script && script.equals(settings.get("targetDurationSourceScript")))) return explicit;
        }
        if(!(source.get("script") instanceof String script) || script.isBlank()
                || !(source.get("scriptDraft") instanceof String draft) || !trim(script).equals(trim(draft))) return null;
        try {
            return ((Number)CreationStudioScriptPolicy.brief(source.get("scriptBrief"),true).get("durationSeconds")).doubleValue();
        } catch(BusinessException invalidLegacyBrief) {
            return null;
        }
    }

    /** A selected refinement retains its own frozen length, even when the whole film has a target. */
    static Double scope(String operation,Map<String,Object> source) {
        if(!CreationStudioAiService.targeted(operation)) return resolve(source);
        if(!(source.get("targetShots") instanceof List<?> shots) || shots.isEmpty()) return null;
        double total=0;
        for(Object value:shots) {
            // Old receipts can lack duration; do not invent a length for those historical inputs.
            if(!(value instanceof Map<?,?> shot) || shot.get("durationSeconds")==null) return null;
            total+=seconds(shot.get("durationSeconds"),30,"待细化或优化镜头的冻结时长无效");
        }
        return total;
    }

    static void freeze(String operation,Map<String,Object> source,Map<String,Object> context) {
        Double target=resolve(source);
        if(target!=null) context.put("targetDurationSeconds",target);
        if(CreationStudioAiService.targeted(operation)) {
            Double local=scope(operation,source);
            if(local!=null) context.put("scopeDurationSeconds",local);
        }
    }

    static void validate(String operation,Map<String,Object> source,List<Map<String,Object>> shots) {
        Double expected=scope(operation,source);
        if(expected==null) return;
        double actual=shots.stream().mapToDouble(shot->((Number)shot.get("durationSeconds")).doubleValue()).sum();
        requireMatch(expected,actual,CreationStudioAiService.refinement(operation)?"选中镜头的冻结总时长":"目标成片总时长");
    }

    /** Guard new paid shot requests and new full-film compositions using the saved authored draft. */
    static void validateAuthored(Map<String,Object> source) {
        Double expected=resolve(source);
        if(expected==null || !(source.get("shots") instanceof List<?> shots) || shots.isEmpty()) return;
        double actual=0;
        for(Object value:shots) {
            if(!(value instanceof Map<?,?> shot))throw new BusinessException(ErrorCode.BAD_REQUEST,"当前分镜结构无效，请先重新编排");
            actual+=seconds(shot.get("durationSeconds"),30,"当前分镜时长无效，请先重新编排");
        }
        requireMatch(expected,actual,"目标成片总时长");
    }

    private static void requireMatch(double expected,double actual,String label) {
        if(Math.abs(Math.round(actual*1000)-Math.round(expected*1000))>100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,String.format(Locale.ROOT,
                    "分镜总时长为%s秒，与%s%s秒不符；原文未删改，候选未应用，请在目标时长内重新编排，不能裁切、缩放或省略原文硬凑时长",
                    display(actual),label,display(expected)));
        }
    }

    private static double seconds(Object value,int max,String message) {
        if(!(value instanceof Number number) || !Double.isFinite(number.doubleValue()) || number.doubleValue()<1 || number.doubleValue()>max)
            throw new BusinessException(ErrorCode.BAD_REQUEST,message);
        return number.doubleValue();
    }
    private static String display(double seconds) {return java.math.BigDecimal.valueOf(seconds).stripTrailingZeros().toPlainString();}
    private static String trim(String value) {
        int first=0,last=value.length();
        while(first<last&&JS_WHITESPACE.indexOf(value.charAt(first))>=0)first++;
        while(last>first&&JS_WHITESPACE.indexOf(value.charAt(last-1))>=0)last--;
        return value.substring(first,last);
    }
}
