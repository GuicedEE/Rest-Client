// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client;

import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

final class RestClientPayload {
    private RestClientPayload() {}

    static byte[] encode(ObjectMapper mapper, Object body) {
        return body instanceof byte[] bytes ? bytes : mapper.writeValueAsBytes(body);
    }

    @SuppressWarnings("unchecked")
    static <T> T decode(ObjectMapper mapper, byte[] body, Type type, Class<T> rawType) {
        if (rawType == String.class) return (T) new String(body, StandardCharsets.UTF_8);
        if (rawType == byte[].class) return (T) body;
        return mapper.readValue(body, mapper.getTypeFactory().constructType(type));
    }

    static <T> T response(int status, String reason, Class<T> type, Supplier<String> text, Supplier<T> decode) {
        if (status < 200 || status >= 300) throw new RestClientException(status, reason, text.get());
        try {
            return decode.get();
        } catch (Exception error) {
            throw new RestClientException(
                    status, "Deserialization failed for " + type.getSimpleName(), text.get(), error);
        }
    }
}
