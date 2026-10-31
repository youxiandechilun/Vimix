package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Map;
import java.util.Set;

/** Opt-in supplement; the original engine messages and historical requests stay exact. */
final class OriginalStoryboardStaticFrames {
    private OriginalStoryboardStaticFrames() { }
    // Keep v1 immutable. A future instruction change must use another contract version.
    private static final String V1="Vimix原版分镜静态首帧扩展v1：以上原版分镜JSON、台词、动作、时间轴和素材引用合同保持不变。"
            +"仅在同一个JSON根对象额外返回vimixShotDetails数组，每个原始shots元素对应一项："
            +"{\"sourceShotIndex\":1,\"firstFramePrompt\":\"该源镜0秒的完整静态画面\"}。"
            +"sourceShotIndex从1开始，严格对应本次模型原始shots数组顺序，不是客户端后续拆分或合并的镜头编号；不要重排或新增原镜来适配扩展。"
            +"firstFramePrompt最多2000字符，按本镜已确认事实写清主体身份、起始姿态和持物、视线朝向、人物与物品的左右及前后距离、"
            +"景别机位与画面边界、前中后景、场景材质布置以及已有光线方向和明暗；保留有用的具体视觉细节，不堆空泛画质词，不编造未知外观或布景。"
            +"它只描述本源镜0秒的一张静态图，保持此刻实际状态，为接下来的动作保留可见空间；"
            +"本镜随后发生的变化不得提前完成，同场续接承接前镜末态，已完成的动作不重新开始，不把正在延续的动作重置回最初。"
            +"不把完整动作过程、已经完成的转移、未抵达的终点、后续剧情、镜头切换或多格画面提前放入首帧。"
            +"连续动作、表演和运镜继续完整写在原版时间轴及原结构中，不用扩展替换或删减动态描述。"
            +"扩展不能改变剧本明确的总时长或镜头数量，不为凑足15/30秒逻辑段新增镜头、重复动作或延长成片。"
            +"只附加上述字段，不输出第二份JSON或Markdown，不生成图片或视频。";

    static String instructions(String operation,Map<String,Object> request) {
        String original=(String)request.get("system");
        if(!(request.get("outputContract") instanceof Map<?,?> contract)
                ||!"vimix-original-shot-details".equals(contract.get("kind")))return original;
        if(!"ORIGINAL_STORYBOARD".equals(operation)||!contract.keySet().equals(Set.of("kind","version"))
                ||!(contract.get("version") instanceof Number version)||version.doubleValue()!=1.0)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"原版静态首帧扩展版本或适用操作无效，尚未提交文字任务");
        return original+"\n\n"+V1;
    }
}
