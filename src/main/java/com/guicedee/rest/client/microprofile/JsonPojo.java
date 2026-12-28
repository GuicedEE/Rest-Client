// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.guicedee.client.IGuiceContext;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;

import static com.guicedee.modules.services.jsonrepresentation.ObjectBinderKeys.DefaultObjectMapper;

/**
 * JSON for any other type. Jakarta JSON Binding is used when it is present, through the client's own context resolver or
 * a shared default instance, because the MicroProfile REST Client specification requires it; without a JSON-B
 * implementation the client uses the Guiced default Jackson mapper, as the REST server does.
 */
final class JsonPojo implements MessageBodyReader<Object>, MessageBodyWriter<Object> {
    private static volatile ObjectMapper mapper;

    private final Entities entities;
    /** Resolved lazily and once, on the first entity that needs it. */
    private volatile Object jsonb;
    private volatile boolean jsonbResolved;

    JsonPojo(Entities entities) {
        this.entities = entities;
    }

    private static boolean json(MediaType m) {
        return m != null && ("json".equalsIgnoreCase(m.getSubtype()) || m.getSubtype().toLowerCase().endsWith("+json"));
    }

    @Override
    public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) {
        return json(m) && type != void.class && type != Void.class;
    }

    @Override
    public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) {
        return json(m);
    }

    @Override
    public long getSize(Object value, Class<?> type, Type g, Annotation[] a, MediaType m) {
        return -1;
    }

    private static ObjectMapper mapper() {
        ObjectMapper value = mapper;
        if (value == null) {
            synchronized (JsonPojo.class) {
                value = mapper;
                if (value == null) mapper = value = IGuiceContext.get(DefaultObjectMapper);
            }
        }
        return value;
    }

    /**
     * The JSON-B instance for the type: the one a registered context resolver offers, otherwise the shared default when
     * a JSON-B implementation is present, as the MicroProfile REST Client specification requires. Null selects Jackson.
     */
    private Object jsonb(Class<?> type) {
        if (!JsonbSupport.AVAILABLE) return null;
        if (entities.providers().resolvers.length != 0) {
            if (!jsonbResolved) {
                jsonb = JsonbSupport.lookup(entities, type);
                jsonbResolved = jsonb != null;
            }
            if (jsonb != null) return jsonb;
        }
        return JsonbSupport.defaultInstance();
    }

    @Override
    public Object readFrom(Class<Object> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                           InputStream in) throws IOException {
        Object binding = jsonb(type);
        try {
            if (binding != null) return JsonbSupport.read(binding, in, g);
            ObjectMapper objectMapper = mapper();
            return objectMapper.readValue(in, objectMapper.constructType(g));
        } catch (RuntimeException failure) {
            if (failure instanceof ProcessingException) throw failure;
            throw new ProcessingException("Cannot read " + g.getTypeName() + " from JSON", failure);
        }
    }

    @Override
    public void writeTo(Object value, Class<?> type, Type g, Annotation[] a, MediaType m,
                        MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
        Object binding = jsonb(type);
        try {
            if (binding != null) JsonbSupport.write(binding, value, g, out);
            else mapper().writeValue(out, value);
        } catch (RuntimeException failure) {
            throw new ProcessingException("Cannot write " + g.getTypeName() + " as JSON", failure);
        }
    }
}
