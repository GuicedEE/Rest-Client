// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ParamConverter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ProcessingException;
import org.eclipse.microprofile.rest.client.ext.AsyncInvocationInterceptor;
import org.eclipse.microprofile.rest.client.ext.AsyncInvocationInterceptorFactory;
import org.eclipse.microprofile.rest.client.ext.ClientHeadersFactory;
import org.eclipse.microprofile.rest.client.ext.QueryParamStyle;
import org.eclipse.microprofile.rest.client.ext.ResponseExceptionMapper;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the calls of one client proxy. Everything that can be decided before a request exists was decided when the
 * client was built: the interface model, the sorted providers, the transport. What is left per call is filling a
 * request from the arguments, running the filters, the wire, and turning the answer into the declared return value.
 */
final class ClientEngine implements InvocationHandler {
    static final String INVOKED_METHOD = "org.eclipse.microprofile.rest.client.invokedMethod";
    private static final Annotation[] NO_ANNOTATIONS = new Annotation[0];
    private static final Object NONE = new Object();

    /** The answer of the converter providers for one parameter, value class and declared type. */
    private record Resolved(Class<?> raw, Type declared, Object converter) {}

    private static final Object NO_CONVERTER = new Object();
    private static final Resolved[] NONE_YET = new Resolved[0];

    /** What every proxy built by one builder call shares, sub-resources included. */
    static final class Shared {
        final URI baseUri;
        final ProviderSet providers;
        final Registrations configuration;
        final Entities entities;
        final HttpTransport transport;
        final Executor executor;
        final QueryParamStyle queryStyle;
        final HeaderMap<Object> headers;
        final boolean customMappers;
        final AtomicBoolean closed = new AtomicBoolean();
        /** The parameter converter resolved for a parameter and the type of a value, or NO_CONVERTER: asked once, not per call. */
        final Map<RestInterface.Param, Resolved[]> converters = new ConcurrentHashMap<>();

        Shared(URI baseUri, ProviderSet providers, Registrations configuration, HttpTransport transport,
               Executor executor, QueryParamStyle queryStyle, HeaderMap<Object> headers) {
            this.baseUri = baseUri;
            this.providers = providers;
            this.configuration = configuration;
            this.entities = new Entities(providers, configuration);
            this.transport = transport;
            this.executor = executor;
            this.queryStyle = queryStyle;
            this.headers = headers;
            boolean custom = false;
            for (ResponseExceptionMapper<?> mapper : providers.mappers) {
                custom |= mapper != DefaultResponseExceptionMapper.INSTANCE;
            }
            this.customMappers = custom;
        }
    }

    private final Shared shared;
    private final RestInterface model;
    private final URI base;
    private volatile Object proxy;

    ClientEngine(Shared shared, RestInterface model, URI base) {
        this.shared = shared;
        this.model = model;
        this.base = base;
    }

    Shared shared() {
        return shared;
    }

    /** Creates the proxy for the interface; every proxy can also be closed. */
    @SuppressWarnings("unchecked")
    <T> T newProxy() {
        Class<?> type = model.type;
        Class<?>[] interfaces = Closeable.class.isAssignableFrom(type)
                ? new Class<?>[] {type} : new Class<?>[] {type, Closeable.class};
        Object created = Proxy.newProxyInstance(type.getClassLoader(), interfaces, this);
        this.proxy = created;
        return (T) created;
    }

    // ---- dispatch --------------------------------------------------------------------------------------------

    @Override
    public Object invoke(Object self, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> self == args[0];
                case "hashCode" -> System.identityHashCode(self);
                default -> model.type.getName() + "@" + Integer.toHexString(System.identityHashCode(self));
            };
        }
        RestInterface.RestMethod rm = model.lookup(method);
        if (rm == null && method.getName().equals("close") && method.getParameterCount() == 0) {
            shared.closed.set(true);
            return null;
        }
        if (shared.closed.get()) {
            throw new IllegalStateException("The client of " + model.type.getName() + " is closed");
        }
        if (rm == null) {
            if (method.isDefault()) return InvocationHandler.invokeDefault(self, method, args);
            throw new UnsupportedOperationException("The method " + method + " is not a REST client operation");
        }
        return switch (rm.kind) {
            case SUBRESOURCE -> subresource(rm, args);
            case ASYNC -> async(self, rm, args);
            case PUBLISHER -> SsePublisher.create(this, self, rm, args);
            default -> complete(rm, exchange(self, rm, args));
        };
    }

    private Object subresource(RestInterface.RestMethod rm, Object[] args) {
        Request request = new Request();
        fill(rm, args, request);
        String path = request.path == null ? rm.template.expand(name -> null) : rm.template.expand(request.path::get);
        ClientEngine child = new ClientEngine(shared, RestInterface.of(rm.subresource), target(base, path, null, null));
        return child.newProxy();
    }

    // ---- asynchronous calls ----------------------------------------------------------------------------------

    private Object async(Object self, RestInterface.RestMethod rm, Object[] args) {
        AsyncInvocationInterceptorFactory[] factories = shared.providers.asyncFactories;
        AsyncInvocationInterceptor[] interceptors = new AsyncInvocationInterceptor[factories.length];
        for (int i = 0; i < factories.length; i++) {
            interceptors[i] = factories[i].newInterceptor();
            interceptors[i].prepareContext();
        }
        CompletableFuture<Object> future = new CompletableFuture<>();
        shared.executor.execute(() -> {
            for (int i = interceptors.length - 1; i >= 0; i--) interceptors[i].applyContext();
            Object result = null;
            Throwable failure = null;
            try {
                result = complete(rm, exchange(self, rm, args));
            } catch (Throwable thrown) {
                failure = thrown;
            } finally {
                try {
                    for (AsyncInvocationInterceptor interceptor : interceptors) interceptor.removeContext();
                } catch (Throwable removal) {
                    if (failure == null) failure = removal;
                }
            }
            if (failure != null) future.completeExceptionally(failure);
            else future.complete(result);
        });
        return future;
    }

    // ---- the call --------------------------------------------------------------------------------------------

    /** Sends the request and runs the response side up to, and including, the exception mappers. */
    ClientResponse exchange(Object self, RestInterface.RestMethod rm, Object[] args) {
        Map<String, Object> properties = new HashMap<>(8);
        properties.put(INVOKED_METHOD, rm.method);
        Request request = new Request();
        fill(rm, args, request);

        HeaderMap<Object> headers = new HeaderMap<>();
        headers.putSingle("Accept", rm.accept);
        replaceDefaults(headers, shared.headers);
        boolean form = request.form != null;
        Object entity = form ? new Form(request.form) : request.entity;
        MediaType contentType = rm.contentType;
        if (form && MediaType.APPLICATION_JSON_TYPE.equals(contentType)) {
            contentType = MediaType.APPLICATION_FORM_URLENCODED_TYPE;
        }
        if (entity != null) headers.putSingle("Content-Type", contentType);
        for (RestInterface.HeaderSpec spec : rm.headers) {
            if (spec.compute == null) {
                List<Object> values = new ArrayList<>(spec.values.length);
                for (String value : spec.values) values.add(value);
                addHeader(headers, spec.name, values);
            }
        }

        String path = request.path == null ? rm.template.expand(name -> null) : rm.template.expand(request.path::get);
        URI uri = target(base, path, request.matrix, request.query);
        Class<?> entityClass = null;
        Type entityType = null;
        Annotation[] entityAnnotations = NO_ANNOTATIONS;
        if (entity != null) {
            entityClass = entity.getClass();
            entityAnnotations = form || request.entityParam == null ? NO_ANNOTATIONS : request.entityParam.annotations;
            entityType = !form && request.entityParam != null && request.entityParam.raw.isAssignableFrom(entityClass)
                    ? request.entityParam.generic : entityClass;
        }
        RequestContext context = new RequestContext(shared.configuration, properties, rm.httpMethod, uri, headers,
                entity, entityClass, entityType, entityAnnotations);

        for (RestInterface.HeaderSpec spec : rm.headers) {
            if (spec.compute != null) computeHeader(self, spec, context);
        }
        if (request.headers != null) {
            for (Map.Entry<String, List<Object>> entry : request.headers.entrySet()) {
                headers.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
        }
        if (request.cookies != null) headers.putSingle("Cookie", String.join("; ", request.cookies));

        ClientHeadersFactory factory = shared.providers.headersFactory;
        if (factory != null) {
            MultivaluedMap<String, String> updated = factory.update(new MultivaluedHashMap<>(), HeaderMap.texts(headers));
            headers.clear();
            if (updated != null) {
                for (Map.Entry<String, List<String>> entry : updated.entrySet()) {
                    headers.put(entry.getKey(), new ArrayList<Object>(entry.getValue()));
                }
            }
        }

        ClientResponse response = null;
        try {
            for (ClientRequestFilter filter : shared.providers.requestFilters) {
                filter.filter(context);
                if (context.aborted() != null) break;
            }
            if (context.aborted() != null) {
                response = ClientResponse.of(shared.entities, context.aborted());
            } else {
                response = send(context);
            }
            response.setProperties(properties);
            ClientResponseFilter[] filters = shared.providers.responseFilters;
            if (filters.length > 0) {
                var responseContext = response.context();
                for (ClientResponseFilter filter : filters) filter.filter(context, responseContext);
            }
        } catch (IOException failure) {
            throw new ProcessingException(failure);
        }
        mapErrors(response);
        return response;
    }

    private ClientResponse send(RequestContext context) throws IOException {
        byte[] body = null;
        if (context.hasEntity()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(256);
            MediaType type = context.getMediaType();
            shared.entities.write(context.getEntity(), context.getEntityClass(), context.getEntityType(),
                    context.entityAnnotations(), type == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : type,
                    context.getHeaders(), out, context.propertyMap());
            body = out.toByteArray();
        }
        HttpTransport.Reply reply = shared.transport.send(context.getMethod(), context.getUri(),
                (HeaderMap<?>) context.getHeaders(), body);
        return new ClientResponse(shared.entities, reply.status(), null, reply.headers(), reply.body());
    }

    private void mapErrors(ClientResponse response) {
        ResponseExceptionMapper<?>[] mappers = shared.providers.mappers;
        if (mappers.length == 0) return;
        int status = response.status();
        if (!shared.customMappers && status < 400) return;
        MultivaluedMap<String, Object> headers = response.getHeaders();
        boolean buffered = false;
        for (ResponseExceptionMapper<?> mapper : mappers) {
            if (!mapper.handles(status, headers)) continue;
            if (!buffered) {
                response.bufferEntity();
                buffered = true;
            }
            Throwable thrown = mapper.toThrowable(response);
            if (thrown != null) throw ClientEngine.<RuntimeException>sneaky(thrown);
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> E sneaky(Throwable thrown) throws E {
        throw (E) thrown;
    }

    /** Turns the response into the declared return value. */
    Object complete(RestInterface.RestMethod rm, ClientResponse response) {
        switch (rm.kind) {
            case RESPONSE:
                return response;
            case VOID:
                response.close();
                return null;
            default:
                if (rm.resultRaw == Response.class) return response;
                if (response.status() >= 400 || !response.hasEntity()) {
                    response.close();
                    return null;
                }
                return response.readEntity(castClass(rm.resultRaw), rm.resultType, NO_ANNOTATIONS);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Class<T> castClass(Class<?> type) {
        return (Class<T>) type;
    }

    // ---- headers ---------------------------------------------------------------------------------------------

    private static boolean isDefaulted(String name) {
        return name.equalsIgnoreCase("Accept") || name.equalsIgnoreCase("Content-Type");
    }

    private static void replaceDefaults(HeaderMap<Object> headers, HeaderMap<Object> source) {
        for (Map.Entry<String, List<Object>> entry : source.entrySet()) addHeader(headers, entry.getKey(), entry.getValue());
    }

    private static void addHeader(HeaderMap<Object> headers, String name, List<Object> values) {
        if (isDefaulted(name)) headers.put(name, new ArrayList<>(values));
        else {
            for (Object value : values) headers.add(name, value);
        }
    }

    private void computeHeader(Object self, RestInterface.HeaderSpec spec, RequestContext context) {
        Method compute = spec.compute;
        Object[] arguments;
        if (spec.computeNeedsName && spec.computeNeedsContext) arguments = new Object[] {spec.name, context};
        else if (spec.computeNeedsName) arguments = new Object[] {spec.name};
        else if (spec.computeNeedsContext) arguments = new Object[] {context};
        else arguments = new Object[0];
        Object result;
        try {
            if (java.lang.reflect.Modifier.isStatic(compute.getModifiers())) {
                compute.trySetAccessible();
                result = compute.invoke(null, arguments);
            } else {
                result = InvocationHandler.invokeDefault(self, compute, arguments);
            }
        } catch (InvocationTargetException failure) {
            if (!spec.required) return;
            throw ClientEngine.<RuntimeException>sneaky(failure.getCause());
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        } catch (Throwable failure) {
            if (!spec.required) return;
            throw ClientEngine.<RuntimeException>sneaky(failure);
        }
        if (result == null) return;
        List<Object> values = new ArrayList<>();
        if (result instanceof String[] many) {
            for (String value : many) values.add(value);
        } else {
            values.add(result);
        }
        addHeader(context.headerMap(), spec.name, values);
    }

    // ---- arguments -------------------------------------------------------------------------------------------

    /** The pieces a request is made from, gathered from the arguments. */
    private static final class Request {
        Map<String, String> path;
        StringBuilder query;
        StringBuilder matrix;
        HeaderMap<Object> headers;
        List<String> cookies;
        MultivaluedHashMap<String, String> form;
        Object entity;
        RestInterface.Param entityParam;
        /** Comma separated style: name to the values collected so far, in order. */
        Map<String, List<String>> joined;
    }

    private void fill(RestInterface.RestMethod rm, Object[] args, Request request) {
        RestInterface.Param[] params = rm.params;
        for (int i = 0; i < params.length; i++) {
            RestInterface.Param param = params[i];
            Object value = args == null ? null : args[i];
            if (param.kind == RestInterface.ParamKind.ENTITY) {
                request.entity = value;
                request.entityParam = param;
            } else {
                collect(param, value, request);
            }
        }
        if (request.joined != null) {
            for (Map.Entry<String, List<String>> entry : request.joined.entrySet()) {
                appendQuery(request, entry.getKey(), String.join(",", entry.getValue()), true);
            }
        }
    }

    private void collect(RestInterface.Param param, Object value, Request request) {
        switch (param.kind) {
            case PATH -> {
                if (value == null) {
                    throw new IllegalArgumentException("The path parameter " + param.name + " is null");
                }
                if (request.path == null) request.path = new HashMap<>(4);
                request.path.put(param.name, convert(param, value));
            }
            case QUERY -> {
                if (value == null) return;
                List<String> values = strings(param, value);
                if (values.isEmpty()) return;
                switch (shared.queryStyle) {
                    case COMMA_SEPARATED -> {
                        if (request.joined == null) request.joined = new java.util.LinkedHashMap<>();
                        request.joined.computeIfAbsent(param.name, k -> new ArrayList<>())
                                .add(String.join(",", encodeAll(values)));
                    }
                    case ARRAY_PAIRS -> {
                        for (String item : values) appendQuery(request, param.name + "[]", item, false);
                    }
                    default -> {
                        for (String item : values) appendQuery(request, param.name, item, false);
                    }
                }
            }
            case HEADER -> {
                if (value == null) return;
                if (request.headers == null) request.headers = new HeaderMap<>();
                List<Object> values = new ArrayList<>();
                values.addAll(strings(param, value));
                request.headers.put(param.name, values);
            }
            case COOKIE -> {
                if (value == null) return;
                if (request.cookies == null) request.cookies = new ArrayList<>(2);
                for (String item : strings(param, value)) request.cookies.add(param.name + "=" + item);
            }
            case MATRIX -> {
                if (value == null) return;
                if (request.matrix == null) request.matrix = new StringBuilder();
                for (String item : strings(param, value)) {
                    request.matrix.append(';').append(UriTemplate.encodeSegment(param.name)).append('=')
                            .append(UriTemplate.encodeSegment(item));
                }
            }
            case FORM -> {
                if (value == null) return;
                if (request.form == null) request.form = new MultivaluedHashMap<>();
                for (String item : strings(param, value)) request.form.add(param.name, item);
            }
            case BEAN -> {
                if (value == null) return;
                for (RestInterface.Member member : param.bean.members) {
                    Object memberValue;
                    try {
                        memberValue = member.value(value);
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException(failure);
                    }
                    collect(member.param, memberValue, request);
                }
            }
            default -> throw new IllegalStateException(String.valueOf(param.kind));
        }
    }

    private static List<String> encodeAll(List<String> values) {
        List<String> encoded = new ArrayList<>(values.size());
        for (String value : values) encoded.add(UriTemplate.encodeQuery(value));
        return encoded;
    }

    private static void appendQuery(Request request, String name, String value, boolean encoded) {
        if (request.query == null) request.query = new StringBuilder();
        else request.query.append('&');
        request.query.append(UriTemplate.encodeQuery(name)).append('=')
                .append(encoded ? value : UriTemplate.encodeQuery(value));
    }

    /** The argument as one text, or several for a collection or an array. */
    private List<String> strings(RestInterface.Param param, Object value) {
        if (value instanceof Collection<?> collection) {
            List<String> values = new ArrayList<>(collection.size());
            Type element = elementType(param.generic);
            for (Object item : collection) {
                if (item != null) values.add(convertElement(param, item, element));
            }
            return values;
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<String> values = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                Object item = java.lang.reflect.Array.get(value, i);
                if (item != null) values.add(convertElement(param, item, item.getClass()));
            }
            return values;
        }
        return List.of(convert(param, value));
    }

    private static Type elementType(Type generic) {
        if (generic instanceof ParameterizedType parameterized && parameterized.getActualTypeArguments().length == 1) {
            return parameterized.getActualTypeArguments()[0];
        }
        if (generic instanceof GenericArrayType array) return array.getGenericComponentType();
        return null;
    }

    private String convert(RestInterface.Param param, Object value) {
        if (value.getClass().isArray() || value instanceof Collection<?>) {
            return strings(param, value).get(0);
        }
        return convertElement(param, value, param.generic);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private String convertElement(RestInterface.Param param, Object value, Type declared) {
        if (value instanceof String text && shared.providers.converters.length == 0) return text;
        if (shared.providers.converters.length > 0) {
            Object converter = converter(param, value.getClass(), declared);
            if (converter != NO_CONVERTER) return ((ParamConverter) converter).toString(value);
        }
        return value instanceof Enum<?> e ? e.toString() : HeaderMap.text(value);
    }

    /**
     * The converter of the first provider that offers one for the parameter and the class of the value. The providers
     * answer for the same arguments every time, so the answer is kept and the providers are not asked again.
     */
    private Object converter(RestInterface.Param param, Class<?> raw, Type declared) {
        Resolved[] known = shared.converters.getOrDefault(param, NONE_YET);
        for (Resolved entry : known) {
            if (entry.raw == raw && java.util.Objects.equals(entry.declared, declared)) return entry.converter;
        }
        Type generic = declared == null || !RestInterface.raw(declared).isAssignableFrom(raw) ? raw : declared;
        Object found = NO_CONVERTER;
        for (ParamConverterProvider provider : shared.providers.converters) {
            ParamConverter<?> converter = provider.getConverter(raw, generic, param.annotations);
            if (converter != null) {
                found = converter;
                break;
            }
        }
        Resolved learned = new Resolved(raw, declared, found);
        shared.converters.merge(param, new Resolved[] {learned}, (old, single) -> {
            for (Resolved present : old) {
                // another thread resolved the same converter first
                if (present.raw == raw && java.util.Objects.equals(present.declared, declared)) return old;
            }
            Resolved[] grown = java.util.Arrays.copyOf(old, old.length + 1);
            grown[old.length] = learned;
            return grown;
        });
        return found;
    }

    // ---- target ----------------------------------------------------------------------------------------------

    private static URI target(URI base, String path, StringBuilder matrix, StringBuilder query) {
        String basePath = base.getRawPath() == null ? "" : base.getRawPath();
        String full = UriTemplate.join(basePath, path);
        StringBuilder text = new StringBuilder(64);
        if (base.getScheme() != null) text.append(base.getScheme()).append(':');
        if (base.getRawAuthority() != null) text.append("//").append(base.getRawAuthority());
        text.append(full);
        if (matrix != null) text.append(matrix);
        String baseQuery = base.getRawQuery();
        if (baseQuery != null || query != null) {
            text.append('?');
            if (baseQuery != null) text.append(baseQuery);
            if (baseQuery != null && query != null) text.append('&');
            if (query != null) text.append(query);
        }
        return URI.create(text.toString());
    }
}
