// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The request a filter sees and may change before it is sent, or may answer by aborting it. */
final class RequestContext implements ClientRequestContext {
    private static final Annotation[] NO_ANNOTATIONS = new Annotation[0];

    private final Registrations configuration;
    private final Map<String, Object> properties;
    private final HeaderMap<Object> headers;
    private String method;
    private URI uri;
    private Object entity;
    private Class<?> entityClass;
    private Type entityType;
    private Annotation[] entityAnnotations = NO_ANNOTATIONS;
    private Response aborted;

    RequestContext(Registrations configuration, Map<String, Object> properties, String method, URI uri,
                   HeaderMap<Object> headers, Object entity, Class<?> entityClass, Type entityType,
                   Annotation[] entityAnnotations) {
        this.configuration = configuration;
        this.properties = properties;
        this.method = method;
        this.uri = uri;
        this.headers = headers;
        this.entity = entity;
        this.entityClass = entityClass;
        this.entityType = entityType;
        this.entityAnnotations = entityAnnotations == null ? NO_ANNOTATIONS : entityAnnotations;
    }

    Response aborted() {
        return aborted;
    }

    Annotation[] entityAnnotations() {
        return entityAnnotations;
    }

    HeaderMap<Object> headerMap() {
        return headers;
    }

    Map<String, Object> propertyMap() {
        return properties;
    }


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

    @Override public Object getProperty(String name) { return properties.get(name); }
    @Override public Collection<String> getPropertyNames() { return properties.keySet(); }
    @Override public void setProperty(String name, Object object) {
        if (object == null) properties.remove(name);
        else properties.put(name, object);
    }
    @Override public void removeProperty(String name) { properties.remove(name); }
    @Override public URI getUri() { return uri; }
    @Override public void setUri(URI value) { uri = value; }
    @Override public String getMethod() { return method; }
    @Override public void setMethod(String value) { method = value; }
    @Override public MultivaluedMap<String, Object> getHeaders() { return headers; }

    @Override
    public MultivaluedMap<String, String> getStringHeaders() {
        return HeaderMap.texts(headers);
    }

    @Override
    public String getHeaderString(String name) {
        return HeaderMap.join(headers.get(name));
    }

    @Override
    public Date getDate() {
        String value = getHeaderString("Date");
        if (value == null) return null;
        try {
            return Date.from(ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    @Override
    public Locale getLanguage() {
        String value = getHeaderString("Content-Language");
        return value == null ? null : Locale.forLanguageTag(value);
    }

    @Override
    public MediaType getMediaType() {
        Object value = headers.getFirst("Content-Type");
        if (value == null) return null;
        if (value instanceof MediaType type) return type;
        return MediaType.valueOf(value.toString());
    }

    @Override
    public List<MediaType> getAcceptableMediaTypes() {
        List<MediaType> types = new ArrayList<>();
        List<Object> values = headers.get("Accept");
        if (values != null) {
            for (Object value : values) {
                if (value instanceof MediaType type) {
                    types.add(type);
                    continue;
                }
                for (String part : value.toString().split(",")) {
                    if (!part.isBlank()) types.add(MediaType.valueOf(part.trim()));
                }
            }
        }
        return types;
    }

    @Override
    public List<Locale> getAcceptableLanguages() {
        List<Locale> locales = new ArrayList<>();
        List<Object> values = headers.get("Accept-Language");
        if (values != null) {
            for (Object value : values) {
                for (String part : value.toString().split(",")) {
                    String tag = part.split(";")[0].trim();
                    if (!tag.isEmpty()) locales.add(tag.equals("*") ? Locale.ROOT : Locale.forLanguageTag(tag));
                }
            }
        }
        return locales;
    }

    @Override
    public Map<String, Cookie> getCookies() {
        Map<String, Cookie> cookies = new LinkedHashMap<>();
        List<Object> values = headers.get("Cookie");
        if (values != null) {
            for (Object value : values) {
                if (value instanceof Cookie cookie) {
                    cookies.put(cookie.getName(), cookie);
                    continue;
                }
                for (String pair : value.toString().split(";")) {
                    int equals = pair.indexOf('=');
                    if (equals > 0) {
                        String name = pair.substring(0, equals).trim();
                        cookies.put(name, new Cookie.Builder(name).value(pair.substring(equals + 1).trim()).build());
                    }
                }
            }
        }
        return cookies;
    }

    @Override public boolean hasEntity() { return entity != null; }
    @Override public Object getEntity() { return entity; }
    @Override public Class<?> getEntityClass() { return entityClass; }
    @Override public Type getEntityType() { return entityType; }

    @Override
    public void setEntity(Object value) {
        entity = value;
        entityClass = value == null ? null : value.getClass();
        entityType = entityClass;
    }

    @Override
    public void setEntity(Object value, Annotation[] annotations, MediaType mediaType) {
        setEntity(value);
        entityAnnotations = annotations == null ? NO_ANNOTATIONS : annotations;
        if (mediaType != null) headers.putSingle("Content-Type", mediaType);
    }

    @Override public Annotation[] getEntityAnnotations() { return entityAnnotations; }

    @Override
    public OutputStream getEntityStream() {
        throw new IllegalStateException("The entity stream is only available to writer interceptors");
    }

    @Override
    public void setEntityStream(OutputStream outputStream) {
        throw new IllegalStateException("The entity stream is only available to writer interceptors");
    }

    @Override
    public Client getClient() {
        return null;
    }

    @Override
    public Configuration getConfiguration() {
        return configuration;
    }

    @Override
    public void abortWith(Response response) {
        aborted = response;
    }

    /** The entity type to hand to the writer, taken from the declaration of the parameter when known. */
    void declareEntity(Class<?> raw, Type generic) {
        this.entityClass = raw;
        this.entityType = generic;
    }
}
