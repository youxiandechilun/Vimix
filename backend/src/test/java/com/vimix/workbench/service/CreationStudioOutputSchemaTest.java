package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Native structured output constrains framing, not ownership or original-text validation. */
class CreationStudioOutputSchemaTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };

    @Test void everyNativeOperationHasAnExplicitClosedObjectContractAndSubmissionInstructions() {
        var expected=new LinkedHashMap<>(Map.of("SCRIPT_CREATE","screenplay","SCRIPT_RECOMMEND","scriptRecommendation",
                "ASSETS","assets","ASSET_AUDIT","coverage","ASSET_DESCRIPTION","description",
                "STORYBOARD","shots","STORYBOARD_SPLIT","shots","STORYBOARD_DETAIL","shots",
                "STORYBOARD_REFINE","shots","STORYBOARD_REGENERATE","shots"));expected.put("VIDEO_PROMPT","shots");
        expected.forEach((operation,field)->{
            var schema=CreationStudioOutputSchema.forOperation(operation);
            assertNotNull(schema,operation);assertEquals("object",schema.get("type"));assertEquals(false,schema.get("additionalProperties"));
            assertTrue(((Map<?,?>)schema.get("properties")).containsKey(field),operation);
            assertTrue(((List<?>)schema.get("required")).contains(field),operation);
            var instructions=CreationStudioOutputSchema.instructions(operation);
            assertTrue(instructions.contains("submit_result"),operation);
            assertFalse(instructions.contains("不调用工具"),"The former blanket instruction must not forbid the output channel");
        });
    }

    @Test void storyboardRequiresTheEntireShotAndExactSourceShapeWithIdsOnlyForRefinements() {
        for(String operation:List.of("STORYBOARD","STORYBOARD_SPLIT","STORYBOARD_DETAIL","STORYBOARD_REFINE","STORYBOARD_REGENERATE")) {
            var shots=(Map<?,?>)((Map<?,?>)CreationStudioOutputSchema.forOperation(operation).get("properties")).get("shots");
            var item=(Map<?,?>)shots.get("items");var fields=(Map<?,?>)item.get("properties");var required=(List<?>)item.get("required");
            assertEquals(false,item.get("additionalProperties"));
            assertTrue(required.containsAll(List.of("title","scene","visual","durationSeconds","characters","props","characterLooks",
                    "shotSize","camera","cameraPosition","startState","endState","transition","sources")),operation);
            assertEquals(CreationStudioAiService.refinement(operation),required.contains("id"));
            assertEquals("integer",((Map<?,?>)fields.get("durationSeconds")).get("type"));
            assertEquals(2000,((Map<?,?>)fields.get("firstFramePrompt")).get("maxLength"));
            assertFalse(fields.containsKey("videoPrompt"));
            assertFalse(required.contains("videoPrompt"),"New storyboarding only writes structure; the writer is a separate operation");
            var old=(Map<?,?>)((Map<?,?>)((Map<?,?>)CreationStudioOutputSchema.forOperation(operation,true).get("properties")).get("shots")).get("items");
            assertEquals(!"STORYBOARD_SPLIT".equals(operation),((List<?>)old.get("required")).contains("videoPrompt"));
            assertEquals(16000,((Map<?,?>)((Map<?,?>)old.get("properties")).get("videoPrompt")).get("maxLength"));
            assertFalse(required.contains("firstFramePrompt"),"Historical results may omit the separate static frame field");
            var source=(Map<?,?>)((Map<?,?>)fields.get("sources")).get("items");
            assertEquals(List.of("beatId","start","end","startSeconds","endSeconds"),source.get("required"));
            assertEquals(false,source.get("additionalProperties"));
            var ranges=(Map<?,?>)source.get("properties");
            assertEquals("integer",((Map<?,?>)ranges.get("start")).get("type"));
            assertEquals("integer",((Map<?,?>)ranges.get("end")).get("type"));
            assertEquals("number",((Map<?,?>)ranges.get("startSeconds")).get("type"));
        }
    }

    @Test void recommendationAssetsAndDescriptionExposeTheirOperationSpecificContract() {
        var recommendation=(Map<?,?>)((Map<?,?>)CreationStudioOutputSchema.forOperation("SCRIPT_RECOMMEND").get("properties")).get("scriptRecommendation");
        assertTrue(((List<?>)recommendation.get("required")).containsAll(List.of("idea","characterCount","sceneCount","durationSeconds","genre","characters","scenes","props","dialogueStyle")));
        var assets=(Map<?,?>)((Map<?,?>)CreationStudioOutputSchema.forOperation("ASSETS").get("properties")).get("assets");
        assertTrue(((List<?>)((Map<?,?>)assets.get("items")).get("required")).contains("sourceText"));
        var description=CreationStudioOutputSchema.forOperation("ASSET_DESCRIPTION");
        assertEquals(List.of("description"),description.get("required"));
        assertEquals(java.util.Set.of("description"),((Map<?,?>)description.get("properties")).keySet());
        var writer=(Map<?,?>)((Map<?,?>)CreationStudioOutputSchema.forOperation("VIDEO_PROMPT").get("properties")).get("shots");
        var item=(Map<?,?>)writer.get("items");var fields=(Map<?,?>)item.get("properties");
        assertEquals(java.util.Set.of("id","videoPrompt","firstFrameDecision"),fields.keySet());
        assertEquals(List.of("id","videoPrompt","firstFrameDecision"),item.get("required"));assertEquals(false,item.get("additionalProperties"));
        var decision=(Map<?,?>)fields.get("firstFrameDecision");var decisionFields=(Map<?,?>)decision.get("properties");
        assertEquals(List.of("mode","reason"),decision.get("required"));assertEquals(false,decision.get("additionalProperties"));
        assertEquals(List.of("GENERATE","PREVIOUS_TAIL"),((Map<?,?>)decisionFields.get("mode")).get("enum"));
        assertEquals(300,((Map<?,?>)decisionFields.get("reason")).get("maxLength"));
    }

    @Test void originalWireOperationsDoNotGetANativeSchema() {
        for(String operation:List.of("ORIGINAL_STORYBOARD","ORIGINAL_STORYBOARD_REORDER","ORIGINAL_STORYBOARD_CALIBRATION",
                "ORIGINAL_ASSETS","ORIGINAL_ASSET_COVERAGE","ORIGINAL_ASSET_DESCRIPTION"))
            assertNull(CreationStudioOutputSchema.forOperation(operation),operation);
    }

    @Test void completeEightShotObjectPassesButIdenticalObjectWithTrailingSummaryStillFailsStrictDecoding() {
        var source=source();String object=JSON.writeValueAsString(reply());
        var result=CreationStudioAiResult.validate(JSON,"STORYBOARD",JSON.writeValueAsString(source),object);
        assertEquals(8,((List<?>)result.get("shots")).size());
        // The observed failure shape is kept strict: no regex truncation or accepting a partial reply.
        assertThrows(RuntimeException.class,()->CreationStudioAiResult.validate(JSON,"STORYBOARD",JSON.writeValueAsString(source),
                object+" 成品共8镜，每镜6秒，总时长48秒。"));
    }

    @Test void structuredShapeCannotBypassOriginalCoverageRealAssetRegistryOrConfiguredVideoLimit() {
        for(String mutation:List.of("source","asset","duration")) {
            var reply=JSON.readValue(JSON.writeValueAsString(reply()),MAP);
            var first=(Map<String,Object>)((List<?>)reply.get("shots")).getFirst();
            if(mutation.equals("source"))first.put("sources",List.of(piece("beat-2",0,1,0,6)));
            if(mutation.equals("asset"))first.put("props",List.of("模型新造的道具"));
            if(mutation.equals("duration"))first.put("durationSeconds",7);
            assertThrows(BusinessException.class,()->CreationStudioAiResult.validate(JSON,"STORYBOARD",JSON.writeValueAsString(source()),JSON.writeValueAsString(reply)),mutation);
        }
    }

    private static Map<String,Object> source() {
        String script="【场景：库房】\n甲拿起盒子。\n甲停下。\n甲：你来了？\n乙：我在门口等你。\n甲递出盒子。\n【场景：院门】\n甲在门口挥手，然后离开。\n乙把盒子放好，再抬头看去。";
        var source=new LinkedHashMap<String,Object>();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("shots",List.of());
        source.put("settings",Map.of("aspectRatio","9:16","visualStyle","水彩","durationSeconds",15));
        source.put("assets",List.of(Map.of("id","a","kind","character","name","甲"),Map.of("id","b","kind","character","name","乙"),
                Map.of("id","room","kind","scene","name","库房"),Map.of("id","gate","kind","scene","name","院门"),Map.of("id","box","kind","prop","name","盒子")));
        source.put("compatibleStoryboardContext",CompatibleStoryboardPolicy.freeze("STORYBOARD",source,6));source.put("storyboardVideoLimitSeconds",6);return source;
    }
    private static Map<String,Object> reply() {
        var beats=(List<Map<String,Object>>)source().get("beats");var lengths=new LinkedHashMap<String,Integer>();
        beats.forEach(beat->lengths.put((String)beat.get("id"),((String)beat.get("text")).length()));
        var shots=new ArrayList<Map<String,Object>>();
        shots.add(shot("库房",List.of(piece("beat-2",0,lengths.get("beat-2"),0,6))));
        shots.add(shot("库房",List.of(piece("beat-3",0,lengths.get("beat-3"),0,6))));
        shots.add(shot("库房",List.of(piece("beat-4",0,lengths.get("beat-4"),0,2),piece("beat-5",0,lengths.get("beat-5"),2,6))));
        shots.add(shot("库房",List.of(piece("beat-6",0,lengths.get("beat-6"),0,6))));
        shots.add(shot("院门",List.of(piece("beat-8",0,lengths.get("beat-8"),0,6))));
        shots.add(shot("院门",List.of(piece("beat-8",lengths.get("beat-8"),lengths.get("beat-8"),0,6))));
        shots.add(shot("院门",List.of(piece("beat-9",0,lengths.get("beat-9"),0,6))));
        shots.add(shot("院门",List.of(piece("beat-9",lengths.get("beat-9"),lengths.get("beat-9"),0,6))));
        return Map.of("shots",shots,"warnings",List.of());
    }
    private static Map<String,Object> shot(String scene,List<Map<String,Object>> pieces) {
        var shot=new LinkedHashMap<String,Object>();shot.put("title","按原文拍摄");shot.put("scene",scene);shot.put("visual","按所引原文呈现动作和说话顺序");
        shot.put("durationSeconds",6);shot.put("characters",List.of("甲","乙"));shot.put("props",List.of("盒子"));shot.put("characterLooks",Map.of("甲","甲","乙","乙"));
        shot.put("shotSize","中景");shot.put("camera","固定");shot.put("cameraPosition","平视");shot.put("startState","承接原文起始状态");shot.put("endState","完成本镜动作");shot.put("transition","rebuild");shot.put("sources",pieces);return shot;
    }
    private static Map<String,Object> piece(String id,int start,int end,double begin,double finish) {return Map.of("beatId",id,"start",start,"end",end,"startSeconds",begin,"endSeconds",finish);}
}
