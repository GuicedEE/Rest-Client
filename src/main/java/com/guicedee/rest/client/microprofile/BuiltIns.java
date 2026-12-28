// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The entity providers every client has: text, bytes, streams, forms, primitives, JSON-P and JSON. */
final class BuiltIns {
    private BuiltIns() {}

    static MessageBodyReader<?>[] readers(Entities entities) {
        return entities.builtInReaders();
    }

    static MessageBodyWriter<?>[] writers(Entities entities) {
        return entities.builtInWriters();
    }

    static MessageBodyReader<?>[] createReaders(Entities entities) {
        List<MessageBodyReader<?>> readers = new ArrayList<>(List.of(new Text(), new Bytes(), new Stream(), new Chars(),
                new FormBody(), new Primitives()));
        if (JsonSupport.JSONP) readers.add(JsonSupport.jsonpReader());
        readers.add(new JsonPojo(entities));
        return readers.toArray(new MessageBodyReader<?>[0]);
    }

    static MessageBodyWriter<?>[] createWriters(Entities entities) {
        List<MessageBodyWriter<?>> writers = new ArrayList<>(List.of(new Text(), new Bytes(), new Stream(), new Chars(),
                new FormBody(), new Primitives(), new MultipartWriter()));
        if (JsonSupport.JSONP) writers.add(JsonSupport.jsonpWriter());
        writers.add(new JsonPojo(entities));
        return writers.toArray(new MessageBodyWriter<?>[0]);
    }

    static Charset charset(MediaType type) {
        if (type != null) {
            String name = type.getParameters().get("charset");
            if (name != null) {
                try {
                    return Charset.forName(name);
                } catch (RuntimeException unsupported) {
                    // Fall back to UTF-8.
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private abstract static class Body<T> implements MessageBodyReader<T>, MessageBodyWriter<T> {
        @Override
        public long getSize(T value, Class<?> type, Type generic, Annotation[] annotations, MediaType mediaType) {
            return -1;
        }
    }

    /** Text for any media type. */
    private static final class Text extends Body<String> {
        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == String.class; }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == String.class; }

        @Override
        public String readFrom(Class<String> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                               InputStream in) throws IOException {
            return new String(in.readAllBytes(), charset(m));
        }

        @Override
        public void writeTo(String value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            out.write(value.getBytes(charset(m)));
        }
    }

    private static final class Bytes extends Body<byte[]> {
        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == byte[].class; }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == byte[].class; }

        @Override
        public byte[] readFrom(Class<byte[]> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                               InputStream in) throws IOException {
            return in.readAllBytes();
        }

        @Override
        public void writeTo(byte[] value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            out.write(value);
        }
    }

    private static final class Stream extends Body<InputStream> {
        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == InputStream.class; }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return InputStream.class.isAssignableFrom(type); }

        @Override
        public InputStream readFrom(Class<InputStream> type, Type g, Annotation[] a, MediaType m,
                                    MultivaluedMap<String, String> h, InputStream in) {
            return in;
        }

        @Override
        public void writeTo(InputStream value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            try (value) {
                value.transferTo(out);
            }
        }
    }

    private static final class Chars extends Body<Reader> {
        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return type == Reader.class; }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return Reader.class.isAssignableFrom(type); }

        @Override
        public Reader readFrom(Class<Reader> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                               InputStream in) {
            return new InputStreamReader(in, charset(m));
        }

        @Override
        public void writeTo(Reader value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            try (value) {
                java.io.StringWriter text = new java.io.StringWriter();
                value.transferTo(text);
                out.write(text.toString().getBytes(charset(m)));
            }
        }
    }

    /** URL-encoded forms, as a map or as a {@link Form}. */
    private static final class FormBody extends Body<Object> {
        private static boolean form(Class<?> type, Type generic) {
            if (type == Form.class) return true;
            if (!MultivaluedMap.class.isAssignableFrom(type)) return false;
            if (generic instanceof ParameterizedType parameterized) {
                Type[] arguments = parameterized.getActualTypeArguments();
                return arguments.length == 2 && arguments[0] == String.class && arguments[1] == String.class;
            }
            return true;
        }

        private static boolean urlEncoded(MediaType m) {
            return m == null || MediaType.APPLICATION_FORM_URLENCODED_TYPE.isCompatible(m);
        }

        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return form(type, g) && urlEncoded(m); }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return form(type, g) && urlEncoded(m); }

        @Override
        public Object readFrom(Class<Object> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                               InputStream in) throws IOException {
            Charset charset = charset(m);
            Form form = new Form();
            String body = new String(in.readAllBytes(), charset);
            if (!body.isEmpty()) {
                for (String pair : body.split("&")) {
                    int equals = pair.indexOf('=');
                    String name = equals < 0 ? pair : pair.substring(0, equals);
                    String value = equals < 0 ? "" : pair.substring(equals + 1);
                    form.param(URLDecoder.decode(name, charset), URLDecoder.decode(value, charset));
                }
            }
            return (Object) type == (Object) Form.class ? form : form.asMap();
        }

        @Override
        public void writeTo(Object value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            MultivaluedMap<String, String> map = value instanceof Form form ? form.asMap() : castMap(value);
            Charset charset = charset(m);
            StringBuilder encoded = new StringBuilder();
            for (Map.Entry<String, List<String>> entry : map.entrySet()) {
                for (String item : entry.getValue()) {
                    if (!encoded.isEmpty()) encoded.append('&');
                    encoded.append(URLEncoder.encode(entry.getKey(), charset)).append('=')
                            .append(item == null ? "" : URLEncoder.encode(item, charset));
                }
            }
            out.write(encoded.toString().getBytes(charset));
        }

        @SuppressWarnings("unchecked")
        private static MultivaluedMap<String, String> castMap(Object value) {
            return (MultivaluedMap<String, String>) value;
        }
    }

    /** Numbers, booleans and characters as plain text. */
    private static final class Primitives extends Body<Object> {
        private static Class<?> boxed(Class<?> type) {
            if (!type.isPrimitive()) return type;
            if (type == int.class) return Integer.class;
            if (type == long.class) return Long.class;
            if (type == boolean.class) return Boolean.class;
            if (type == double.class) return Double.class;
            if (type == float.class) return Float.class;
            if (type == short.class) return Short.class;
            if (type == byte.class) return Byte.class;
            return Character.class;
        }

        private static boolean simple(Class<?> type) {
            Class<?> boxed = boxed(type);
            return boxed == Integer.class || boxed == Long.class || boxed == Boolean.class || boxed == Double.class
                    || boxed == Float.class || boxed == Short.class || boxed == Byte.class
                    || boxed == Character.class;
        }

        @Override public boolean isReadable(Class<?> type, Type g, Annotation[] a, MediaType m) { return simple(type); }
        @Override public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) { return simple(type); }

        @Override
        public Object readFrom(Class<Object> type, Type g, Annotation[] a, MediaType m, MultivaluedMap<String, String> h,
                               InputStream in) throws IOException {
            String text = new String(in.readAllBytes(), charset(m)).trim();
            Class<?> boxed = boxed(type);
            if (boxed == Integer.class) return Integer.valueOf(text);
            if (boxed == Long.class) return Long.valueOf(text);
            if (boxed == Boolean.class) return Boolean.valueOf(text);
            if (boxed == Double.class) return Double.valueOf(text);
            if (boxed == Float.class) return Float.valueOf(text);
            if (boxed == Short.class) return Short.valueOf(text);
            if (boxed == Byte.class) return Byte.valueOf(text);
            return text.isEmpty() ? null : text.charAt(0);
        }

        @Override
        public void writeTo(Object value, Class<?> type, Type g, Annotation[] a, MediaType m,
                            MultivaluedMap<String, Object> h, OutputStream out) throws IOException {
            out.write(String.valueOf(value).getBytes(charset(m)));
        }
    }
}
