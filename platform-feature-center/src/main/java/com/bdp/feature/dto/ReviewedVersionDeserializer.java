package com.bdp.feature.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import java.io.IOException;

// Do not let Jackson coerce a fractional, string or overflowing version into a valid review.
public final class ReviewedVersionDeserializer extends JsonDeserializer<Integer> {
    @Override
    public Integer deserialize(JsonParser input, DeserializationContext context) throws IOException {
        if (!input.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            input.skipChildren();
            return null;
        }
        var value = input.getBigIntegerValue();
        return value.signum() > 0 && value.bitLength() <= 31 ? value.intValue() : null;
    }
}
