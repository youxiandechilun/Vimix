package com.vimix.workbench.service;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Read-only legacy preview. This never changes normal parsing or publishes a result. */
final class LegacyStudioResultCandidate {
    private LegacyStudioResultCandidate() { }
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private static final JsonMapper STRICT_JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    static Optional<Map<String,Object>> recover(String operation,String source,Map<String,Object> retained) {
        if(!CreationStudioAiService.storyboard(operation)||!Boolean.FALSE.equals(retained.get("modelResponseTruncated"))
                ||!(retained.get("modelResponse") instanceof String raw)||raw.isBlank()||raw.length()>1_000_000)return Optional.empty();
        String candidate=singleObject(raw);if(candidate==null)return Optional.empty();
        try {
            var object=STRICT_JSON.readValue(candidate,MAP);
            boolean currentVideoPrompt=StudioVideoPrompt.enabled(STRICT_JSON.readValue(source,MAP));
            if(!matches(CreationStudioOutputSchema.forOperation(operation,currentVideoPrompt),object))return Optional.empty();
            return Optional.of(CreationStudioAiResult.validate(STRICT_JSON,operation,source,candidate));
        } catch(RuntimeException invalid) { return Optional.empty(); }
    }

    /** A leading object followed only by plain commentary; no guessed prefix, fences or second JSON value. */
    private static String singleObject(String raw) {
        String text=raw.strip();if(text.isEmpty()||text.charAt(0)!='{')return null;
        boolean quoted=false,escaped=false;var stack=new ArrayDeque<Character>();
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;continue;}
            if(c=='"'){quoted=true;continue;}
            if(c=='{'||c=='[')stack.push(c);
            else if(c=='}'||c==']') {
                if(stack.isEmpty()||stack.pop()!=(c=='}'?'{':'['))return null;
                if(stack.isEmpty()) {
                    String suffix=text.substring(i+1).strip();
                    if(!suffix.isEmpty()&&"-0123456789tfn".indexOf(suffix.charAt(0))>=0)return null;
                    for(int j=0;j<suffix.length();j++)if("{}[]\"`".indexOf(suffix.charAt(j))>=0)return null;
                    return text.substring(0,i+1);
                }
            }
        }
        return null;
    }

    /** Apply the exact finite schema vocabulary emitted by CreationStudioOutputSchema, including unknown-field rejection. */
    private static boolean matches(Map<?,?> schema,Object value) {
        if(schema==null)return false;
        if(schema.get("enum") instanceof List<?> choices&&!choices.contains(value))return false;
        return switch(String.valueOf(schema.get("type"))) {
            case "object" -> {
                if(!(value instanceof Map<?,?> object))yield false;
                Map<?,?> properties=schema.get("properties") instanceof Map<?,?> fields?fields:Map.of();
                if(schema.get("required") instanceof List<?> required&&!object.keySet().containsAll(required))yield false;
                boolean valid=true;
                for(var entry:object.entrySet()) {
                    Object child=properties.get(entry.getKey());
                    if(child==null)child=schema.get("additionalProperties");
                    if(!(child instanceof Map<?,?> childSchema)||!matches(childSchema,entry.getValue())){valid=false;break;}
                }
                yield valid;
            }
            case "array" -> {
                if(!(value instanceof List<?> list)||!(schema.get("items") instanceof Map<?,?> items))yield false;
                if(schema.get("maxItems") instanceof Number max&&list.size()>max.intValue())yield false;
                yield list.stream().allMatch(item->matches(items,item));
            }
            case "string" -> value instanceof String text&&(!(schema.get("maxLength") instanceof Number max)||text.length()<=max.intValue());
            case "boolean" -> value instanceof Boolean;
            case "integer","number" -> {
                if(!(value instanceof Number number)||!Double.isFinite(number.doubleValue()))yield false;
                double actual=number.doubleValue();
                yield (!"integer".equals(schema.get("type"))||actual==Math.rint(actual))
                        &&(!(schema.get("minimum") instanceof Number min)||actual>=min.doubleValue())
                        &&(!(schema.get("maximum") instanceof Number max)||actual<=max.doubleValue());
            }
            default -> false;
        };
    }
}
