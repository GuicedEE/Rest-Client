// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.json.bind.Jsonb;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;

/** Jakarta JSON Binding access, loaded only when the JSON-B API is present. */
final class JsonbSupport {
    static final boolean AVAILABLE = present();

    private JsonbSupport() {}

    private static boolean present() {
        try {
            Class.forName("jakarta.json.bind.Jsonb", false, JsonbSupport.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    /** The shared default instance, created on first use; null when no JSON-B implementation can be provided. */
    static Object defaultInstance() {
        return Default.INSTANCE;
    }

    private static final class Default {
        static final Jsonb INSTANCE = create();

        private static Jsonb create() {
            try {
                return jakarta.json.bind.JsonbBuilder.create();
            } catch (RuntimeException | LinkageError none) {
                return null;
            }
        }
    }

    static Object lookup(Entities entities, Class<?> type) {
        return entities.context(Jsonb.class, type);
    }

    static Object read(Object jsonb, InputStream in, Type type) {
        return ((Jsonb) jsonb).fromJson(in, type);
    }

    static void write(Object jsonb, Object value, Type type, OutputStream out) {
        ((Jsonb) jsonb).toJson(value, type, out);
    }
}
