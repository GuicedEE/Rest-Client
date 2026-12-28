// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.json.Json;
import jakarta.json.JsonReader;
import jakarta.json.JsonStructure;
import jakarta.json.JsonValue;
import jakarta.json.JsonWriter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;

/** JSON-P entities, present only when Jakarta JSON Processing is on the module path. */
final class JsonSupport {
    /** True when Jakarta JSON Processing resolves; nothing here loads without it. */
    static final boolean JSONP = present("jakarta.json.JsonValue");

    private JsonSupport() {}

    private static boolean present(String name) {
        try {
            Class.forName(name, false, JsonSupport.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    static MessageBodyReader<?> jsonpReader() {
        return new Jsonp();
    }

    static MessageBodyWriter<?> jsonpWriter() {
        return new Jsonp();
    }

    private static final class Jsonp implements MessageBodyReader<JsonValue>, MessageBodyWriter<JsonValue> {
        private static boolean json(MediaType m) {
            return m == null || "json".equalsIgnoreCase(m.getSubtype()) || m.getSubtype().endsWith("+json")
                    || m.isWildcardSubtype();
        }

        @Override
        public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) {
            return JsonValue.class.isAssignableFrom(type) && json(m);
        }

        @Override
        public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) {
            return JsonValue.class.isAssignableFrom(type) && json(m);
        }

        @Override
        public JsonValue readFrom(Class<JsonValue> type, Type g, Annotation[] a, MediaType m,
                                  MultivaluedMap<String, String> h, InputStream in) throws IOException {
            try (JsonReader reader = Json.createReader(new java.io.InputStreamReader(in, BuiltIns.charset(m)))) {
                JsonStructure structure = reader.read();
                if (!type.isInstance(structure)) {
                    throw new jakarta.ws.rs.ProcessingException("Cannot read " + structure.getValueType()
                            + " as " + type.getName());
                }
                return structure;
            } catch (jakarta.json.JsonException invalid) {
                throw new IOException(invalid);
            }
        }

        @Override
        public long getSize(JsonValue value, Class<?> type, Type g, Annotation[] a, MediaType m) {
            return -1;
        }

        @Override
        public void writeTo(JsonValue value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            if (value instanceof JsonStructure structure) {
                try (JsonWriter writer = Json.createWriter(new java.io.OutputStreamWriter(out, BuiltIns.charset(m)))) {
                    writer.write(structure);
                }
            } else {
                out.write(value.toString().getBytes(BuiltIns.charset(m)));
            }
        }
    }
}
