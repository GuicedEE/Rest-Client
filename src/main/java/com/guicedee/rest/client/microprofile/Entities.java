// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.ReaderInterceptorContext;
import jakarta.ws.rs.ext.WriterInterceptor;
import jakarta.ws.rs.ext.WriterInterceptorContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads and writes entities for one client: the interceptors and body providers it registered, then the built-in
 * ones. Provider selection is remembered per type and media type, so a repeated call does not search again.
 */
final class Entities {
    private static final Annotation[] NO_ANNOTATIONS = new Annotation[0];
    private static final Object NONE = new Object();

    private final ProviderSet providers;
    private final Registrations configuration;
    private volatile MessageBodyReader<?>[] builtInReaders;
    private volatile MessageBodyWriter<?>[] builtInWriters;
    private final Selections readers = new Selections();
    private final Selections writers = new Selections();

    /**
     * What was selected for a type and a media type. A hit allocates nothing and builds no text: the type is the first
     * level, the few media types seen for it are compared by their type and subtype.
     */
    private static final class Selections {
        private record Selection(String type, String subtype, Object provider) {}

        private static final Selection[] EMPTY = new Selection[0];
        private final Map<Class<?>, Selection[]> byType = new ConcurrentHashMap<>();

        Object get(Class<?> raw, MediaType mediaType) {
            Selection[] known = byType.getOrDefault(raw, EMPTY);
            String type = mediaType.getType();
            String subtype = mediaType.getSubtype();
            for (Selection selection : known) {
                if (selection.type.equals(type) && selection.subtype.equals(subtype)) return selection.provider;
            }
            return null;
        }

        void put(Class<?> raw, MediaType mediaType, Object provider) {
            Selection selection = new Selection(mediaType.getType(), mediaType.getSubtype(), provider);
            byType.merge(raw, new Selection[] {selection}, (old, single) -> {
                for (Selection present : old) {
                    // another thread selected the same provider first
                    if (present.type.equals(selection.type) && present.subtype.equals(selection.subtype)) return old;
                }
                Selection[] grown = java.util.Arrays.copyOf(old, old.length + 1);
                grown[old.length] = selection;
                return grown;
            });
        }
    }

    Entities(ProviderSet providers, Registrations configuration) {
        this.providers = providers;
        this.configuration = configuration;
    }

    MessageBodyReader<?>[] builtInReaders() {
        MessageBodyReader<?>[] value = builtInReaders;
        if (value == null) builtInReaders = value = BuiltIns.createReaders(this);
        return value;
    }

    MessageBodyWriter<?>[] builtInWriters() {
        MessageBodyWriter<?>[] value = builtInWriters;
        if (value == null) builtInWriters = value = BuiltIns.createWriters(this);
        return value;
    }

    ProviderSet providers() {
        return providers;
    }

    /** The JSON-B instance a registered context resolver offers for the type, if any. */
    Object context(Class<?> contextType, Class<?> forType) {
        for (var resolver : providers.resolvers) {
            Object context = resolver.getContext(forType);
            if (context != null && contextType.isInstance(context)) return context;
        }
        return null;
    }

    // ---- reading ---------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    <T> T read(InputStream input, MediaType mediaType, MultivaluedMap<String, String> headers, Class<T> raw,
               Type generic, Annotation[] annotations, Map<String, Object> properties) throws IOException {
        MessageBodyReader<T> reader = (MessageBodyReader<T>) findReader(raw, generic, annotations, mediaType);
        if (reader == null) {
            throw new ProcessingException("Could not find a MessageBodyReader for type " + generic.getTypeName()
                    + " and media type " + mediaType);
        }
        ReaderInterceptor[] interceptors = providers.readerInterceptors;
        if (interceptors.length == 0) {
            return reader.readFrom(raw, generic, annotations, mediaType, headers, input);
        }
        return (T) new ReaderChain<>(interceptors, reader, raw, generic, annotations, mediaType, headers, input, properties).proceed();
    }

    private MessageBodyReader<?> findReader(Class<?> raw, Type generic, Annotation[] annotations, MediaType mediaType) {
        boolean plain = annotations.length == 0 && generic == raw;
        if (plain) {
            Object cached = readers.get(raw, mediaType);
            if (cached != null) return cached == NONE ? null : (MessageBodyReader<?>) cached;
        }
        MessageBodyReader<?> found = null;
        for (MessageBodyReader<?> candidate : providers.readers) {
            if (consumes(candidate, mediaType) && candidate.isReadable(raw, generic, annotations, mediaType)) {
                found = candidate;
                break;
            }
        }
        if (found == null) {
            for (MessageBodyReader<?> candidate : BuiltIns.readers(this)) {
                if (consumes(candidate, mediaType) && candidate.isReadable(raw, generic, annotations, mediaType)) {
                    found = candidate;
                    break;
                }
            }
        }
        if (plain) readers.put(raw, mediaType, found == null ? NONE : found);
        return found;
    }

    private static boolean consumes(MessageBodyReader<?> reader, MediaType mediaType) {
        Consumes consumes = reader.getClass().getAnnotation(Consumes.class);
        return consumes == null || compatible(consumes.value(), mediaType);
    }

    private static boolean produces(MessageBodyWriter<?> writer, MediaType mediaType) {
        Produces produces = writer.getClass().getAnnotation(Produces.class);
        return produces == null || compatible(produces.value(), mediaType);
    }

    private static boolean compatible(String[] declared, MediaType mediaType) {
        if (declared.length == 0) return true;
        for (String value : declared) {
            for (String part : value.split(",")) {
                if (part.isBlank()) continue;
                try {
                    if (MediaType.valueOf(part.trim()).isCompatible(mediaType)) return true;
                } catch (IllegalArgumentException invalid) {
                    // An unparseable declaration does not match.
                }
            }
        }
        return false;
    }

    private final class ReaderChain<T> implements ReaderInterceptorContext {
        private final ReaderInterceptor[] interceptors;
        private final MessageBodyReader<T> reader;
        private Class<T> raw;
        private Type generic;
        private Annotation[] annotations;
        private MediaType mediaType;
        private final MultivaluedMap<String, String> headers;
        private InputStream input;
        private final Map<String, Object> properties;
        private int next;

        ReaderChain(ReaderInterceptor[] interceptors, MessageBodyReader<T> reader, Class<T> raw, Type generic,
                    Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, String> headers,
                    InputStream input, Map<String, Object> properties) {
            this.properties = properties;
            this.interceptors = interceptors;
            this.reader = reader;
            this.raw = raw;
            this.generic = generic;
            this.annotations = annotations;
            this.mediaType = mediaType;
            this.headers = headers;
            this.input = input;
        }

        @Override
        public Object proceed() throws IOException {
            if (next < interceptors.length) return interceptors[next++].aroundReadFrom(this);
            return reader.readFrom(raw, generic, annotations, mediaType, headers, input);
        }

        @Override public InputStream getInputStream() { return input; }
        @Override public void setInputStream(InputStream stream) { this.input = stream; }
        @Override public MultivaluedMap<String, String> getHeaders() { return headers; }
        @Override public Object getProperty(String name) { return properties.get(name); }
        @Override public Collection<String> getPropertyNames() { return properties.keySet(); }
        @Override public void setProperty(String name, Object value) { properties.put(name, value); }
        @Override public void removeProperty(String name) { properties.remove(name); }
        @Override public Annotation[] getAnnotations() { return annotations; }
        @Override public void setAnnotations(Annotation[] value) { annotations = value; }
        @Override public Class<?> getType() { return raw; }
        @SuppressWarnings("unchecked")
        @Override public void setType(Class<?> type) { raw = (Class<T>) type; }
        @Override public Type getGenericType() { return generic; }
        @Override public void setGenericType(Type type) { generic = type; }
        @Override public MediaType getMediaType() { return mediaType; }
        @Override public void setMediaType(MediaType type) { mediaType = type; }
    }

    // ---- writing ---------------------------------------------------------------------------------------------

    /** Writes the entity to bytes with the headers of a response whose content-type names the media type. */
    byte[] writeToBytes(Object entity, MediaType mediaType, MultivaluedMap<String, String> headers,
                        Map<String, Object> properties) {
        HeaderMap<Object> outgoing = new HeaderMap<>();
        for (Map.Entry<String, java.util.List<String>> entry : headers.entrySet()) {
            outgoing.put(entry.getKey(), new java.util.ArrayList<Object>(entry.getValue()));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            write(entity, entity.getClass(), entity.getClass(), NO_ANNOTATIONS, mediaType, outgoing, bytes, properties);
        } catch (IOException failure) {
            throw new ProcessingException(failure);
        }
        return bytes.toByteArray();
    }

    void write(Object entity, Class<?> raw, Type generic, Annotation[] annotations, MediaType mediaType,
               MultivaluedMap<String, Object> headers, OutputStream out, Map<String, Object> properties)
            throws IOException {
        MessageBodyWriter<?> writer = findWriter(raw, generic, annotations, mediaType);
        if (writer == null) {
            throw new ProcessingException("Could not find a MessageBodyWriter for type " + generic.getTypeName()
                    + " and media type " + mediaType);
        }
        new WriterChain(providers.writerInterceptors, writer, entity, raw, generic, annotations, mediaType, headers, out,
                properties)
                .proceed();
    }

    private MessageBodyWriter<?> findWriter(Class<?> raw, Type generic, Annotation[] annotations, MediaType mediaType) {
        boolean plain = annotations.length == 0 && generic == raw;
        if (plain) {
            Object cached = writers.get(raw, mediaType);
            if (cached != null) return cached == NONE ? null : (MessageBodyWriter<?>) cached;
        }
        MessageBodyWriter<?> found = null;
        for (MessageBodyWriter<?> candidate : providers.writers) {
            if (produces(candidate, mediaType) && candidate.isWriteable(raw, generic, annotations, mediaType)) {
                found = candidate;
                break;
            }
        }
        if (found == null) {
            for (MessageBodyWriter<?> candidate : BuiltIns.writers(this)) {
                if (produces(candidate, mediaType) && candidate.isWriteable(raw, generic, annotations, mediaType)) {
                    found = candidate;
                    break;
                }
            }
        }
        if (plain) writers.put(raw, mediaType, found == null ? NONE : found);
        return found;
    }

    private final class WriterChain implements WriterInterceptorContext {
        private final WriterInterceptor[] interceptors;
        @SuppressWarnings("rawtypes")
        private final MessageBodyWriter writer;
        private Object entity;
        private Class<?> raw;
        private Type generic;
        private Annotation[] annotations;
        private MediaType mediaType;
        private final MultivaluedMap<String, Object> headers;
        private OutputStream out;
        private final Map<String, Object> properties;
        private int next;

        WriterChain(WriterInterceptor[] interceptors, MessageBodyWriter<?> writer, Object entity, Class<?> raw,
                    Type generic, Annotation[] annotations, MediaType mediaType, MultivaluedMap<String, Object> headers,
                    OutputStream out, Map<String, Object> properties) {
            this.properties = properties;
            this.interceptors = interceptors;
            this.writer = writer;
            this.entity = entity;
            this.raw = raw;
            this.generic = generic;
            this.annotations = annotations;
            this.mediaType = mediaType;
            this.headers = headers;
            this.out = out;
        }

        @SuppressWarnings("unchecked")
        @Override
        public void proceed() throws IOException {
            if (next < interceptors.length) {
                interceptors[next++].aroundWriteTo(this);
                return;
            }
            writer.writeTo(entity, raw, generic, annotations, mediaType, headers, out);
        }

        @Override public Object getEntity() { return entity; }
        @Override public void setEntity(Object value) { entity = value; }
        @Override public OutputStream getOutputStream() { return out; }
        @Override public void setOutputStream(OutputStream stream) { out = stream; }
        @Override public MultivaluedMap<String, Object> getHeaders() { return headers; }
        @Override public Object getProperty(String name) { return properties.get(name); }
        @Override public Collection<String> getPropertyNames() { return properties.keySet(); }
        @Override public void setProperty(String name, Object value) { properties.put(name, value); }
        @Override public void removeProperty(String name) { properties.remove(name); }
        @Override public Annotation[] getAnnotations() { return annotations; }
        @Override public void setAnnotations(Annotation[] value) { annotations = value; }
        @Override public Class<?> getType() { return raw; }
        @Override public void setType(Class<?> type) { raw = type; }
        @Override public Type getGenericType() { return generic; }
        @Override public void setGenericType(Type type) { generic = type; }
        @Override public MediaType getMediaType() { return mediaType; }
        @Override public void setMediaType(MediaType type) {
            mediaType = type;
            headers.putSingle("Content-Type", type);
        }
    }

    Registrations configuration() {
        return configuration;
    }
}
