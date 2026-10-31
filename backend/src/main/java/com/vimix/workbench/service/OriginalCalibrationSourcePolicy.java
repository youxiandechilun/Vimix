package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/** Admission projection of original TR's Od/ys inputs (main 32951-33017).
 * It deliberately does not parse, repair or score the AI response. */
final class OriginalCalibrationSourcePolicy {
    private static final String DIRECTOR="智能导演分镜";
    private static final Set<String> TEMPLATES=Set.of(DIRECTOR,"短剧15秒分镜专用","短剧专用15秒分镜","短剧专用30秒分镜",
            "老马AI短剧","短剧专用","首尾帧（弯弓重排）","标准分镜","自由创作");
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final Set<String> EDITOR_MEDIA=Set.of("imageUrl","videoUrl","imageAssetId","videoAssetId","imageCandidateId","videoCandidateId",
            "firstFrameAssetId","firstFrameUrl","firstFrameSignature","firstFrameSignatureVersion","firstFrameSource","firstFrameSourceCandidateId");
    private OriginalCalibrationSourcePolicy() { }

    static void validate(Map<String,Object> request,Map<String,Object> current) {
        if(request==null||integer(request.get("version"))!=1||!"original-storyboard-calibration-v1".equals(request.get("mode"))
                ||!text(request.get("system"),300000)||!text(request.get("content"),500000)
                ||integer(request.get("maxOutputTokens"))!=8192||!text(request.get("modelId"),100)
                ||!text(request.get("singleRequestKey"),64)||!text(request.get("inputSignature"),4000000)
                ||!text(request.get("shotsSignature"),8000000)||!(request.get("sourceScript") instanceof String script)||script.isBlank()
                ||!(request.get("sourceAssets") instanceof List<?>)||!(request.get("sourceSettings") instanceof Map<?,?>)
                ||!(request.get("sourceShots") instanceof List<?>)||!(request.get("sourceOriginalState") instanceof Map<?,?>)
                ||!(request.get("input") instanceof Map<?,?> input)||!(input.get("project") instanceof Map<?,?> project)
                ||!(input.get("scope") instanceof Map<?,?> scope)||!Objects.equals(scope.get("modelId"),request.get("modelId"))
                ||script.length()>50000||!Objects.equals(project.get("scriptText"),script)||!Objects.equals(current.get("script"),script)
                ||!Objects.equals(request.get("template"),scope.get("template")))throw invalid();
        Map<String,Object> frozen=new LinkedHashMap<>();
        frozen.put("script",script);frozen.put("assets",request.get("sourceAssets"));frozen.put("settings",request.get("sourceSettings"));
        frozen.put("shots",request.get("sourceShots"));frozen.put("originalStoryboard",request.get("sourceOriginalState"));
        var before=projection(frozen,scope);var now=projection(current,scope);
        if(!before.equals(now))throw changed();
        var settings=map(request.get("sourceSettings"));
        if(!Objects.equals(project.get("visualStyle"),settings.get("visualStyle")))throw invalid();
        for(var pair:Map.of("characters","character","scenes","scene","props","prop").entrySet()) {
            if(!assetProjection(project.get(pair.getKey()),null,false).equals(assetProjection(frozen.get("assets"),pair.getValue(),false)))throw invalid();
            if(DIRECTOR.equals(scope.get("template"))&&"characters".equals(pair.getKey())
                    &&!assetProjection(project.get(pair.getKey()),null,true).equals(assetProjection(frozen.get("assets"),pair.getValue(),true)))throw invalid();
        }
        if(!(project.get("storyboards") instanceof List<?> nativeShots)||nativeShots.isEmpty()||nativeShots.size()>300)throw invalid();
        if(!withoutMedia(nativeShots).equals(before.get("nativeShots")))throw invalid();
        requireSignatures(request,project,scope,nativeShots);
    }

    private static Map<String,Object> projection(Map<String,Object> source,Map<?,?> scope) {
        var settings=map(source.get("settings"));var state=map(source.get("originalStoryboard"));
        var inference=settings.get("inference") instanceof Map<?,?> value?value:Map.of();
        Object template=inference.get("template");
        if(template==null)template=state.get("template");
        Object preferred=inference.get("preferredDuration");
        if(preferred==null&&state.get("packed") instanceof Map<?,?> packed)preferred=packed.get("durationSeconds");
        long originalDuration=integer(preferred),duration=originalDuration;
        if(Set.of("智能导演分镜","短剧专用15秒分镜","短剧专用30秒分镜").contains(Objects.toString(template,"")))duration=originalDuration==30?30:15;
        else if(Set.of("短剧专用","短剧15秒分镜专用").contains(Objects.toString(template,"")))duration=15;
        if(!TEMPLATES.contains(Objects.toString(template,""))||!Objects.equals(template,scope.get("template"))||duration!=integer(scope.get("duration"))
                ||!List.of(10L,15L,30L).contains(originalDuration)||!(source.get("assets") instanceof List<?>))throw changed();
        requireProjectionCurrent(source,state);
        var result=new LinkedHashMap<String,Object>();
        result.put("script",source.get("script"));result.put("visualStyle",settings.get("visualStyle"));
        result.put("template",template);result.put("duration",duration);
        for(String kind:List.of("character","scene","prop"))result.put(kind,assetProjection(source.get("assets"),kind,false));
        if(DIRECTOR.equals(template)) {
            result.put("identities",assetProjection(source.get("assets"),"character",true));
            // Original Q is a scalar UI settings projection, never reconstructed from a flat timeline.
            var director=new LinkedHashMap<String,Object>();director.put("duration",originalDuration==30?30:15);
            director.put("timingMode",inference.get("timingMode")==null?"fixed":inference.get("timingMode"));
            director.put("density",inference.get("density")==null?"compact":inference.get("density"));
            if(!director.equals(scope.get("directorSettings")))throw changed();
            result.put("directorSettings",director);
        }
        result.put("nativeShots",nativeShots(state));
        return result;
    }

    private static void requireProjectionCurrent(Map<String,Object> source,Map<?,?> state) {
        if(integer(state.get("version"))!=1||!Objects.equals(state.get("sourceScript"),source.get("script"))||!(state.get("editorFingerprint") instanceof String fingerprint)
                ||!(state.get("shotIds") instanceof List<?> ids)||!(source.get("shots") instanceof List<?> shots)||ids.size()!=shots.size())throw invalid();
        for(int i=0;i<ids.size();i++)if(!Objects.equals(ids.get(i),map(shots.get(i)).get("id")))throw invalid();
        try {
            if(!Objects.equals(JSON.readValue(fingerprint,Object.class),editor(shots)))throw changed();
        } catch(BusinessException failure) {throw failure;} catch(RuntimeException failure) {throw invalid();}
    }

    private static List<Map<String,Object>> nativeShots(Map<?,?> state) {
        Object value=state.get("currentShots");
        boolean current=value!=null;
        if(value==null&&state.get("packed") instanceof Map<?,?> packed)value=packed.get("shots");
        if(!(value instanceof List<?> shots)||shots.isEmpty()||shots.size()>300
                ||!(state.get("shotIds") instanceof List<?> ids)||ids.size()!=shots.size()||new java.util.HashSet<>(ids).size()!=ids.size())throw invalid();
        var result=new ArrayList<Map<String,Object>>();
        for(int i=0;i<shots.size();i++) {
            if(!(ids.get(i) instanceof String id)||id.isBlank())throw invalid();
            var shot=new LinkedHashMap<String,Object>(map(shots.get(i)));
            if(current&&shot.get("id")!=null&&!id.equals(shot.get("id")))throw invalid();
            shot.put("id",id);shot.remove("imageUrl");shot.remove("videoTaskId");result.add(shot);
        }
        return result;
    }
    private static List<Map<String,Object>> withoutMedia(List<?> shots) {
        var result=new ArrayList<Map<String,Object>>();
        for(Object value:shots) {var shot=new LinkedHashMap<String,Object>(map(value));shot.remove("imageUrl");shot.remove("videoTaskId");result.add(shot);}
        return result;
    }
    private static void requireSignatures(Map<String,Object> request,Map<?,?> project,Map<?,?> scope,List<?> shots) {
        try {
            if(!Objects.equals(JSON.readValue((String)request.get("shotsSignature"),Object.class),withoutMedia(shots)))throw invalid();
            var signature=map(JSON.readValue((String)request.get("inputSignature"),Object.class));
            for(var field:Map.of("projectId","id","script","scriptText","visualStyle","visualStyle").entrySet())
                if(!Objects.equals(signature.get(field.getKey()),project.get(field.getValue())))throw invalid();
            for(String field:List.of("modelId","duration","template","episodeId"))
                if(!Objects.equals(signature.get(field),scope.get(field)))throw invalid();
            if(!Objects.equals(signature.get("stateReviewModelId"),scope.get("stateReviewModelId")==null?scope.get("modelId"):scope.get("stateReviewModelId")))throw invalid();
            for(String kind:List.of("characters","scenes","props"))
                if(!Objects.equals(signature.get(kind),assetProjection(project.get(kind),null,false)))throw invalid();
            if(DIRECTOR.equals(scope.get("template"))&&(!Objects.equals(signature.get("directorSettings"),scope.get("directorSettings"))
                    ||!Objects.equals(signature.get("identities"),assetProjection(project.get("characters"),null,true))))throw invalid();
        } catch(BusinessException failure) {throw failure;} catch(RuntimeException failure) {throw invalid();}
    }
    private static List<Map<String,Object>> editor(Object value) {
        if(!(value instanceof List<?> shots)||shots.isEmpty()||shots.size()>300)throw invalid();
        var result=new ArrayList<Map<String,Object>>();
        for(Object item:shots) {
            var shot=new LinkedHashMap<String,Object>(map(item));EDITOR_MEDIA.forEach(shot::remove);result.add(shot);
        }
        return result;
    }
    private static List<Map<String,Object>> assetProjection(Object value,String kind,boolean identities) {
        if(!(value instanceof List<?> assets))throw invalid();
        var result=new ArrayList<Map<String,Object>>();
        for(Object item:assets) {
            var asset=map(item);if(kind!=null&&!kind.equals(asset.get("kind")))continue;
            var projected=new LinkedHashMap<String,Object>();
            for(String field:identities?List.of("id","identityId","lookStage","lookEvidence","voiceDescription"):List.of("id","name","description"))
                if(asset.containsKey(field))projected.put(field,asset.get(field));
            result.add(projected);
        }
        return result;
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object value) {
        if(!(value instanceof Map<?,?> map))throw invalid();return (Map<String,Object>)map;
    }
    private static boolean text(Object value,int maximum) { return value instanceof String text&&!text.isBlank()&&text.length()<=maximum; }
    private static long integer(Object value) {return value instanceof Number number&&Double.isFinite(number.doubleValue())&&number.doubleValue()==number.longValue()?number.longValue():Long.MIN_VALUE;}
    private static BusinessException invalid() {return new BusinessException(ErrorCode.BAD_REQUEST,"全片校准冻结来源或消息不完整，尚未提交");}
    private static BusinessException changed() {return new BusinessException(ErrorCode.VERSION_CONFLICT,"剧本、设定或分镜已变化，原校准记录已保留");}
}
