package com.vimix.workbench.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Frozen authoring eligibility. Availability and ownership of media are checked at submission. */
final class StudioFirstFrameDecision {
    static final int VERSION = 2;
    static final int REASON_LIMIT = 300;
    static final List<String> MODES = List.of("GENERATE", "PREVIOUS_TAIL");
    private static final Pattern CUT_OR_TIME_JUMP = Pattern.compile("次日|翌日|第二天|数日后|多年后|数小时后|回忆|闪回|转场|换场|换装|切换机位|跳切");
    private static final Pattern DAY = Pattern.compile("白天|清晨|午后|日景");
    private static final Pattern NIGHT = Pattern.compile("夜晚|深夜|夜景|午夜");

    private StudioFirstFrameDecision() { }

    static boolean required(Map<String,Object> source) {
        return version(source) != 0;
    }

    private static int version(Map<String,Object> source) {
        if (!(source.get(CompatibleStoryboardPolicy.contextKey()) instanceof Map<?,?> context)
                || !context.containsKey("frameDecisionVersion")) return 0;
        Object value = context.get("frameDecisionVersion");
        if (Integer.valueOf(1).equals(value)) return 1;
        if (Integer.valueOf(VERSION).equals(value)) return VERSION;
        throw CompatibleStoryboardPolicy.reject("视频正文任务的首帧决策版本不受支持，原回包保留");
    }

    static String referenceMode(Map<String,Object> source) {
        if (source.get("settings") instanceof Map<?,?> settings && settings.get("video") instanceof Map<?,?> video) {
            Object mode = video.get("referenceMode");
            if ("text".equals(mode) || "first".equals(mode)) return (String) mode;
        }
        return "all";
    }

    /** Full saved document order is the sole source of adjacency, including unselected shots. */
    static Map<Object,Map<?,?>> predecessors(Map<String,Object> source) {
        var result = new LinkedHashMap<Object,Map<?,?>>();
        if (source.get("shots") instanceof List<?> shots) {
            Map<?,?> previous = null;
            for (Object value : shots) {
                Map<?,?> current = value instanceof Map<?,?> shot ? shot : null;
                if (previous != null && current != null) result.put(current.get("id"), previous);
                previous = current;
            }
        }
        return result;
    }

    static Map<Object,List<String>> allowedForTargets(Map<String,Object> source) {
        return allowedForTargets(source, version(source));
    }

    static Map<Object,List<String>> allowedForTargets(Map<String,Object> source, int version) {
        String referenceMode = referenceMode(source);
        var predecessors = predecessors(source);
        var allowed = new LinkedHashMap<Object,List<String>>();
        if (!(source.get("targetShots") instanceof List<?> targets)) return allowed;
        for (int index = 0; index < targets.size(); index++) {
            if (!(targets.get(index) instanceof Map<?,?> shot)) {
                throw CompatibleStoryboardPolicy.reject("首帧决策缺少有效冻结镜头");
            }
            var previous = predecessors.get(shot.get("id"));
            List<String> modes;
            if (version >= VERSION) {
                modes = List.of(requiresPreviousTail(previous, shot) ? "PREVIOUS_TAIL" : "GENERATE");
            } else {
                modes = new ArrayList<>();
                if (!"first".equals(referenceMode)) modes.add("DIRECT");
                if (!"text".equals(referenceMode)) {
                    if (hasStillBasis(shot)) modes.add("GENERATE");
                    if (requiresPreviousTail(previous, shot)) modes.add("PREVIOUS_TAIL");
                }
            }
            if (modes.isEmpty()) {
                throw CompatibleStoryboardPolicy.resultFailure("STUDIO_FRAME_DECISION", index + 1,
                        "第" + (index + 1) + "个所选镜头缺少可用的0秒起点，请补充静态首帧描述或起始状态，或选择手动首帧");
            }
            allowed.put(shot.get("id"), List.copyOf(modes));
        }
        return allowed;
    }

    static boolean hasManualFrame(Map<?,?> shot) {
        Object source=shot.get("firstFrameSource");
        return (source==null || "MANUAL".equals(source)) && shot.get("firstFrameAssetId") instanceof Number id
                && id.doubleValue() == id.longValue() && id.longValue() > 0 && id.longValue() <= 9_007_199_254_740_991L;
    }

    private static boolean hasStillBasis(Map<?,?> shot) {
        return !text(shot, "firstFramePrompt").isEmpty() || !text(shot, "startState").isEmpty()
                || "MANUAL".equals(shot.get("firstFrameSource")) && hasManualFrame(shot);
    }

    static boolean assetOnlyVideo(Map<?,?> shot) {
        return shot.get("videoAssetId") instanceof Number asset && asset.longValue() > 0
                && !(shot.get("videoCandidateId") instanceof Number candidate && candidate.longValue() > 0);
    }

    static boolean requiresPreviousTail(Map<?,?> previous, Map<?,?> shot) {
        return tailEligible(previous, shot) && !assetOnlyVideo(previous);
    }

    static boolean tailEligible(Map<?,?> previous, Map<?,?> shot) {
        if (previous == null || !"continue".equals(shot.get("transition"))) return false;
        if (!sameKnown(previous, "sceneName", shot, "sceneName")
                || !text(previous, "episodeId").equals(text(shot, "episodeId"))
                || !sameKnown(previous, "cameraPosition", shot, "cameraPosition")
                || !sameKnown(previous, "shotSize", shot, "shotSize")
                || !sameKnown(previous, "endState", shot, "startState")) return false;
        if (!(previous.get("characters") instanceof List<?> before) || !(shot.get("characters") instanceof List<?> after)
                || !new HashSet<>(before).equals(new HashSet<>(after))
                || !Objects.equals(looks(previous), looks(shot))) return false;
        String beforeDescription = text(previous, "sceneName") + " " + text(previous, "visual") + " " + text(previous, "endState");
        String afterDescription = text(shot, "sceneName") + " " + text(shot, "visual") + " " + text(shot, "startState");
        return !CUT_OR_TIME_JUMP.matcher(afterDescription).find()
                && !(DAY.matcher(beforeDescription).find() && NIGHT.matcher(afterDescription).find())
                && !(NIGHT.matcher(beforeDescription).find() && DAY.matcher(afterDescription).find());
    }

    private static boolean sameKnown(Map<?,?> before, String beforeKey, Map<?,?> after, String afterKey) {
        String value = text(before, beforeKey);
        return !value.isEmpty() && !Set.of("待细化", "未知", "未指定场景", "未标记场景").contains(value)
                && value.equals(text(after, afterKey));
    }

    private static Object looks(Map<?,?> shot) {
        return shot.containsKey("characterLooks") ? shot.get("characterLooks") : Map.of();
    }

    private static String text(Map<?,?> shot, String field) {
        return shot.get(field) instanceof String value ? value.strip() : "";
    }

    static Map<String,Object> validate(Object value, List<String> allowed, int shotNumber) {
        if (!(value instanceof Map<?,?> decision) || !decision.keySet().equals(Set.of("mode", "reason"))
                || !(decision.get("mode") instanceof String mode)
                || !(decision.get("reason") instanceof String reason) || reason.isBlank() || reason.length() > REASON_LIMIT
                || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw CompatibleStoryboardPolicy.resultFailure("STUDIO_FRAME_DECISION", shotNumber,
                    "第" + shotNumber + "镜首帧决策必须包含有效模式与1至300字的依据，不能附加媒体字段");
        }
        if (allowed == null || !allowed.contains(mode)) {
            throw CompatibleStoryboardPolicy.resultFailure("STUDIO_FRAME_DECISION", shotNumber,
                    "第" + shotNumber + "镜首帧决策不符合冻结的参考模式或前镜连续性，原回包保留");
        }
        return Map.of("mode", mode, "reason", reason.strip());
    }

    static Map<String,Object> reuseCompatibleTail(Map<String,Object> decision,List<String> allowed,Map<?,?> shot) {
        // A proven continuation starts from the delivered frame. An already
        // fixed image is an explicit opening input and remains authoritative.
        boolean fixed=shot.get("firstFrameAssetId") instanceof Number asset&&asset.longValue()>0;
        if (!fixed&&!"PREVIOUS_TAIL".equals(decision.get("mode"))&&allowed.contains("PREVIOUS_TAIL"))
            return Map.of("mode","PREVIOUS_TAIL","reason","前镜的构图、人物造型和结束状态与本镜开场一致，复用前镜视频的实际尾帧。");
        return decision;
    }
}
