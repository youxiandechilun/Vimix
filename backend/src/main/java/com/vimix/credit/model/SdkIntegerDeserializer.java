package com.vimix.credit.model;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/** 计费协议禁止浮点截断和数字字符串隐式转换。 */
public final class SdkIntegerDeserializer extends ValueDeserializer<Long> {
    @Override
    public Long deserialize(JsonParser parser, DeserializationContext context) {
        if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
            return context.reportInputMismatch(Long.class, "SDK 计费数值必须使用 JSON 整数");
        }
        return parser.getLongValue();
    }
}
