// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.ClientResponseContext;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The response of a client call. The headers are kept as text, the way they arrive; the entity is read on demand
 * through the providers of the client that made the call.
 */
final class ClientResponse extends Response {
    private static final Annotation[] NO_ANNOTATIONS = new Annotation[0];

    private final Entities entities;
    private int status;
    private StatusType statusInfo;
    private final HeaderMap<String> headers;
    private InputStream stream;
    private byte[] buffered;
    private Object entityObject;
    private boolean read;
    private boolean closed;
    private java.util.Map<String, Object> properties = new java.util.HashMap<>();

    ClientResponse(Entities entities, int status, String reason, HeaderMap<String> headers, InputStream stream) {
        this.entities = entities;
        this.headers = headers;
        this.stream = stream;
        setStatus(status, reason);
    }

    /** Adopts a response that a filter or provider built, so that every response behaves the same way. */
    static ClientResponse of(Entities entities, Response response) {
        if (response instanceof ClientResponse own) return own;
        ClientResponse adopted = new ClientResponse(entities, response.getStatus(), response.getStatusInfo() == null
                ? null : response.getStatusInfo().getReasonPhrase(), HeaderMap.texts(response.getHeaders()), null);
        Object entity = response.hasEntity() ? response.getEntity() : null;
        if (entity instanceof InputStream input) adopted.stream = input;
        else if (entity != null) adopted.entityObject = entity;
        return adopted;
    }

    /** The property bag of the call this response answers, shared with its interceptors. */
    void setProperties(java.util.Map<String, Object> properties) {
        this.properties = properties;
    }

    int status() {
        return status;
    }

    void setStatus(int status, String reason) {
        this.status = status;
        Status known = Status.fromStatusCode(status);
        this.statusInfo = known != null ? known : new Custom(status, reason == null ? "" : reason);
    }

    HeaderMap<String> textHeaders() {
        return headers;
    }

    InputStream rawStream() {
        return stream;
    }

    void setRawStream(InputStream replacement) {
        this.stream = replacement;
        this.buffered = null;
        this.entityObject = null;
    }

    /** The entity as an object, when a filter supplied one rather than bytes. */
    Object entityObject() {
        return entityObject;
    }

    private record Custom(int code, String reason) implements StatusType {
        @Override public int getStatusCode() { return code; }
        @Override public Status.Family getFamily() { return Status.Family.familyOf(code); }
        @Override public String getReasonPhrase() { return reason; }
    }

    @Override
    public int getStatus() {
        return status;
    }

    @Override
    public StatusType getStatusInfo() {
        return statusInfo;
    }

    @Override
    public Object getEntity() {
        ensureOpen();
        if (entityObject != null) return entityObject;
        if (buffered != null) return new ByteArrayInputStream(buffered);
        return stream;
    }

    @Override
    public <T> T readEntity(Class<T> type) {
        return readEntity(type, type, NO_ANNOTATIONS);
    }

    @Override
    public <T> T readEntity(GenericType<T> type) {
        return readEntity(castClass(type.getRawType()), type.getType(), NO_ANNOTATIONS);
    }

    @Override
    public <T> T readEntity(Class<T> type, Annotation[] annotations) {
        return readEntity(type, type, annotations);
    }

    @Override
    public <T> T readEntity(GenericType<T> type, Annotation[] annotations) {
        return readEntity(castClass(type.getRawType()), type.getType(), annotations);
    }

    @SuppressWarnings("unchecked")
    private static <T> Class<T> castClass(Class<?> type) {
        return (Class<T>) type;
    }

    @SuppressWarnings("unchecked")
    <T> T readEntity(Class<T> raw, java.lang.reflect.Type generic, Annotation[] annotations) {
        ensureOpen();
        if (entityObject != null && raw.isInstance(entityObject)) return (T) entityObject;
        if (entityObject != null) {
            // A filter handed over an object where the caller wants another type: go through the wire form.
            buffered = entities.writeToBytes(entityObject, mediaTypeOrDefault(), headers, properties);
            entityObject = null;
        }
        InputStream input;
        if (buffered != null) {
            input = new ByteArrayInputStream(buffered);
        } else if (stream == null) {
            throw new IllegalStateException("The response has no entity");
        } else {
            if (read) throw new IllegalStateException("The entity of the response was already read");
            input = stream;
        }
        try {
            T value = entities.read(input, mediaTypeOrDefault(), headers, raw, generic, annotations, properties);
            if (buffered == null && raw != InputStream.class) {
                read = true;
                close();
            } else if (buffered == null) {
                read = true;
            }
            return value;
        } catch (IOException failure) {
            throw new ProcessingException(failure);
        }
    }

    private MediaType mediaTypeOrDefault() {
        MediaType type = getMediaType();
        return type != null ? type : MediaType.APPLICATION_OCTET_STREAM_TYPE;
    }

    @Override
    public boolean hasEntity() {
        ensureOpen();
        if (entityObject != null || buffered != null) return entityObject != null || buffered.length > 0;
        if (stream == null) return false;
        try {
            if (!(stream instanceof PushbackInputStream)) stream = new PushbackInputStream(stream, 1);
            PushbackInputStream pushback = (PushbackInputStream) stream;
            int first = pushback.read();
            if (first < 0) return false;
            pushback.unread(first);
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    @Override
    public boolean bufferEntity() {
        ensureOpen();
        if (buffered != null) return true;
        if (stream == null) return false;
        try (InputStream input = stream) {
            buffered = input.readAllBytes();
        } catch (IOException failure) {
            throw new ProcessingException(failure);
        }
        return true;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Closing is best effort.
            }
        }
    }

    private void ensureOpen() {
        if (closed && buffered == null) throw new IllegalStateException("The response is closed");
    }

    @Override
    public MediaType getMediaType() {
        String value = headers.getFirst("Content-Type");
        if (value == null || value.isBlank()) return null;
        try {
            return MediaType.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public Locale getLanguage() {
        String value = headers.getFirst("Content-Language");
        return value == null || value.isBlank() ? null : Locale.forLanguageTag(value.trim());
    }

    @Override
    public int getLength() {
        String value = headers.getFirst("Content-Length");
        try {
            return value == null ? -1 : Integer.parseInt(value.trim());
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    @Override
    public Set<String> getAllowedMethods() {
        Set<String> methods = new LinkedHashSet<>();
        List<String> values = headers.get("Allow");
        if (values != null) {
            for (String line : values) {
                for (String method : line.split(",")) {
                    if (!method.isBlank()) methods.add(method.trim().toUpperCase(Locale.ROOT));
                }
            }
        }
        return methods;
    }

    @Override
    public Map<String, NewCookie> getCookies() {
        Map<String, NewCookie> cookies = new LinkedHashMap<>();
        List<String> values = headers.get("Set-Cookie");
        if (values != null) {
            for (String value : values) {
                try {
                    NewCookie cookie = NewCookie.valueOf(value);
                    cookies.put(cookie.getName(), cookie);
                } catch (IllegalArgumentException invalid) {
                    // A malformed cookie is skipped.
                }
            }
        }
        return cookies;
    }

    @Override
    public EntityTag getEntityTag() {
        String value = headers.getFirst("ETag");
        return value == null ? null : EntityTag.valueOf(value);
    }

    @Override
    public Date getDate() {
        return date("Date");
    }

    @Override
    public Date getLastModified() {
        return date("Last-Modified");
    }

    private Date date(String name) {
        String value = headers.getFirst(name);
        if (value == null) return null;
        try {
            return Date.from(ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    @Override
    public URI getLocation() {
        String value = headers.getFirst("Location");
        return value == null ? null : URI.create(value.trim());
    }

    @Override
    public Set<Link> getLinks() {
        Set<Link> links = new LinkedHashSet<>();
        List<String> values = headers.get("Link");
        if (values != null) {
            for (String value : values) {
                try {
                    links.add(Link.valueOf(value));
                } catch (IllegalArgumentException invalid) {
                    // A malformed link is skipped.
                }
            }
        }
        return links;
    }

    @Override
    public boolean hasLink(String relation) {
        return getLink(relation) != null;
    }

    @Override
    public Link getLink(String relation) {
        for (Link link : getLinks()) {
            if (link.getRels().contains(relation)) return link;
        }
        return null;
    }

    @Override
    public Link.Builder getLinkBuilder(String relation) {
        Link link = getLink(relation);
        return link == null ? null : Link.fromLink(link);
    }

    @Override
    public MultivaluedMap<String, Object> getMetadata() {
        return HeaderMap.objects(headers);
    }

    @Override
    public MultivaluedMap<String, Object> getHeaders() {
        return getMetadata();
    }

    @Override
    public MultivaluedMap<String, String> getStringHeaders() {
        return headers;
    }

    @Override
    public String getHeaderString(String name) {
        return HeaderMap.join(headers.get(name));
    }

    /** The mutable view a response filter works with. */
    ClientResponseContext context() {
        return new Context();
    }

    private final class Context implements ClientResponseContext {

            @Override
        public boolean containsHeaderString(String name, String valueSeparatorRegex, java.util.function.Predicate<String> valuePredicate) {
            java.util.List<?> values = headers.get(name);
            if (values == null) return false;
            for (Object value : values) {
                for (String part : HeaderMap.text(value).split(valueSeparatorRegex)) {
                    if (valuePredicate.test(part.trim())) return true;
                }
            }
            return false;
        }
        @Override public int getStatus() { return status; }
        @Override public void setStatus(int code) { ClientResponse.this.setStatus(code, null); }
        @Override public StatusType getStatusInfo() { return statusInfo; }
        @Override public void setStatusInfo(StatusType info) { ClientResponse.this.setStatus(info.getStatusCode(), info.getReasonPhrase()); }
        @Override public MultivaluedMap<String, String> getHeaders() { return headers; }
        @Override public String getHeaderString(String name) { return ClientResponse.this.getHeaderString(name); }
        @Override public Set<String> getAllowedMethods() { return ClientResponse.this.getAllowedMethods(); }
        @Override public Date getDate() { return ClientResponse.this.getDate(); }
        @Override public Locale getLanguage() { return ClientResponse.this.getLanguage(); }
        @Override public int getLength() { return ClientResponse.this.getLength(); }
        @Override public MediaType getMediaType() { return ClientResponse.this.getMediaType(); }
        @Override public Map<String, NewCookie> getCookies() { return ClientResponse.this.getCookies(); }
        @Override public EntityTag getEntityTag() { return ClientResponse.this.getEntityTag(); }
        @Override public Date getLastModified() { return ClientResponse.this.getLastModified(); }
        @Override public URI getLocation() { return ClientResponse.this.getLocation(); }
        @Override public Set<Link> getLinks() { return ClientResponse.this.getLinks(); }
        @Override public boolean hasLink(String relation) { return ClientResponse.this.hasLink(relation); }
        @Override public Link getLink(String relation) { return ClientResponse.this.getLink(relation); }
        @Override public Link.Builder getLinkBuilder(String relation) { return ClientResponse.this.getLinkBuilder(relation); }
        @Override public boolean hasEntity() { return entityObject != null || buffered != null || stream != null; }
        @Override public InputStream getEntityStream() {
            if (buffered != null) return new ByteArrayInputStream(buffered);
            return stream;
        }
        @Override public void setEntityStream(InputStream replacement) { setRawStream(replacement); }
    }
}
