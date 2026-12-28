// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.MatrixParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.annotation.RegisterClientHeaders;
import org.eclipse.microprofile.rest.client.annotation.RegisterProvider;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;

/**
 * What a client interface declares, worked out once per interface and kept: HTTP methods, path templates, parameters,
 * media types, headers and providers. Validation happens here, so a definition error surfaces when the client is
 * built. Building a request afterwards reads these fields and never inspects an annotation.
 */
final class RestInterface {
    private static final ClassValue<RestInterface> MODELS = new ClassValue<>() {
        @Override
        protected RestInterface computeValue(Class<?> type) {
            return new RestInterface(type);
        }
    };

    /** A provider named by {@code @RegisterProvider}; the priority is -1 when the annotation gave none. */
    record ProviderRef(Class<?> type, int priority) {}

    enum Kind { RESPONSE, ENTITY, VOID, ASYNC, PUBLISHER, SUBRESOURCE }

    enum ParamKind { PATH, QUERY, HEADER, COOKIE, MATRIX, FORM, BEAN, ENTITY }

    /** One parameter or bean member. */
    static final class Param {
        final ParamKind kind;
        final String name;
        final Class<?> raw;
        final Type generic;
        final Annotation[] annotations;
        final Bean bean;

        Param(ParamKind kind, String name, Class<?> raw, Type generic, Annotation[] annotations, Bean bean) {
            this.kind = kind;
            this.name = name;
            this.raw = raw;
            this.generic = generic;
            this.annotations = annotations;
            this.bean = bean;
        }
    }

    /** The annotated members of a bean parameter. */
    static final class Bean {
        final List<Member> members = new ArrayList<>();
    }

    /** A bean field, read directly or through its getter. */
    static final class Member {
        final Param param;
        final Field field;
        final Method getter;

        Member(Param param, Field field, Method getter) {
            this.param = param;
            this.field = field;
            this.getter = getter;
        }

        Object value(Object bean) throws ReflectiveOperationException {
            if (getter != null) return getter.invoke(bean);
            return field.get(bean);
        }
    }

    /** An explicit or computed {@code @ClientHeaderParam}. */
    static final class HeaderSpec {
        final String name;
        final String[] values;
        final boolean required;
        final Method compute;
        final boolean computeNeedsName;
        final boolean computeNeedsContext;

        HeaderSpec(String name, String[] values, boolean required, Method compute, boolean needsName,
                   boolean needsContext) {
            this.name = name;
            this.values = values;
            this.required = required;
            this.compute = compute;
            this.computeNeedsName = needsName;
            this.computeNeedsContext = needsContext;
        }
    }

    /** One interface method. */
    static final class RestMethod {
        final Method method;
        final Kind kind;
        final String httpMethod;
        final String path;
        final UriTemplate template;
        final Param[] params;
        final int entityIndex;
        final String accept;
        final MediaType contentType;
        final HeaderSpec[] headers;
        final Class<?> resultRaw;
        final Type resultType;
        final Class<?>[] declaredExceptions;
        final Class<?> subresource;
        final boolean formParameters;
        /** Mutable per-engine caches are kept by the engine, not here, because converters depend on providers. */
        final int index;

        RestMethod(Method method, Kind kind, String httpMethod, String path, Param[] params, int entityIndex,
                   String accept, MediaType contentType, HeaderSpec[] headers, Class<?> resultRaw, Type resultType,
                   Class<?> subresource, int index) {
            this.method = method;
            this.kind = kind;
            this.httpMethod = httpMethod;
            this.path = path;
            this.template = UriTemplate.parse(path);
            this.params = params;
            this.entityIndex = entityIndex;
            this.accept = accept;
            this.contentType = contentType;
            this.headers = headers;
            this.resultRaw = resultRaw;
            this.resultType = resultType;
            this.declaredExceptions = method.getExceptionTypes();
            this.subresource = subresource;
            boolean form = false;
            for (Param param : params) form |= param.kind == ParamKind.FORM;
            this.formParameters = form;
            this.index = index;
        }
    }

    final Class<?> type;
    final String path;
    final List<ProviderRef> providers = new ArrayList<>();
    final Class<?> headersFactory;
    final boolean headersFactoryDeclared;
    private final Map<Method, RestMethod> methods = new HashMap<>();
    private final Map<String, RestMethod> bySignature = new HashMap<>();
    final RestMethod[] ordered;

    static RestInterface of(Class<?> type) {
        return MODELS.get(type);
    }

    private RestInterface(Class<?> type) {
        if (!type.isInterface()) {
            throw new RestClientDefinitionException(type.getName() + " is not an interface");
        }
        this.type = type;
        Path declared = firstAnnotation(type, Path.class);
        this.path = declared == null ? "" : declared.value();
        for (Class<?> level : hierarchy(type)) {
            for (RegisterProvider provider : level.getAnnotationsByType(RegisterProvider.class)) {
                providers.add(new ProviderRef(provider.value(), provider.priority()));
            }
        }
        RegisterClientHeaders factory = firstAnnotation(type, RegisterClientHeaders.class);
        this.headersFactoryDeclared = factory != null;
        this.headersFactory = factory == null ? null : factory.value();

        HeaderSpec[] interfaceHeaders = headers(type, type.getAnnotationsByType(ClientHeaderParam.class), "interface");
        List<RestMethod> collected = new ArrayList<>();
        for (Method method : type.getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic()) continue;
            if (method.getDeclaringClass() == Object.class) continue;
            if (method.isDefault() && httpMethod(method) == null && !method.isAnnotationPresent(Path.class)) continue;
            RestMethod model = model(method, interfaceHeaders, collected.size());
            if (model == null) continue;
            collected.add(model);
            methods.put(method, model);
            bySignature.put(signature(method), model);
        }
        this.ordered = collected.toArray(new RestMethod[0]);
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    /** The model of the method, which may have been reached through a super-interface. */
    RestMethod lookup(Method method) {
        RestMethod model = methods.get(method);
        return model != null ? model : bySignature.get(signature(method));
    }

    private static List<Class<?>> hierarchy(Class<?> type) {
        List<Class<?>> levels = new ArrayList<>();
        Set<Class<?>> seen = new LinkedHashSet<>();
        List<Class<?>> pending = new ArrayList<>(List.of(type));
        while (!pending.isEmpty()) {
            Class<?> next = pending.remove(0);
            if (seen.add(next)) {
                levels.add(next);
                pending.addAll(Arrays.asList(next.getInterfaces()));
            }
        }
        return levels;
    }

    private static <A extends Annotation> A firstAnnotation(Class<?> type, Class<A> annotation) {
        for (Class<?> level : hierarchy(type)) {
            A found = level.getAnnotation(annotation);
            if (found != null) return found;
        }
        return null;
    }

    private static String httpMethod(Method method) {
        String found = null;
        for (Annotation annotation : method.getAnnotations()) {
            HttpMethod http = annotation.annotationType().getAnnotation(HttpMethod.class);
            if (http == null) continue;
            if (found != null) {
                throw new RestClientDefinitionException("The method " + method + " has more than one HTTP method annotation");
            }
            found = http.value();
        }
        return found;
    }

    private RestMethod model(Method method, HeaderSpec[] interfaceHeaders, int index) {
        String http = httpMethod(method);
        Path methodPath = method.getAnnotation(Path.class);
        String suffix = methodPath == null ? "" : methodPath.value();
        Class<?> returnType = method.getReturnType();
        Class<?> subresource = null;
        Kind kind;
        Class<?> resultRaw = returnType;
        Type resultType = method.getGenericReturnType();
        if (http == null) {
            if (returnType.isInterface() && returnType != Response.class && returnType != CompletionStage.class) {
                kind = Kind.SUBRESOURCE;
                subresource = returnType;
            } else {
                // Not a service method; it fails when invoked, so a definition without one still builds.
                return null;
            }
        } else if (returnType == Response.class) {
            kind = Kind.RESPONSE;
        } else if (returnType == void.class || returnType == Void.class) {
            kind = Kind.VOID;
        } else if (CompletionStage.class.isAssignableFrom(returnType)) {
            kind = Kind.ASYNC;
            resultType = typeArgument(method.getGenericReturnType());
            resultRaw = raw(resultType);
        } else if (returnType.getName().equals("org.reactivestreams.Publisher")) {
            kind = Kind.PUBLISHER;
            resultType = typeArgument(method.getGenericReturnType());
            resultRaw = raw(resultType);
        } else {
            kind = Kind.ENTITY;
        }

        String full = UriTemplate.join(path, suffix);
        Parameters parameters = parameters(method);
        Set<String> declared = UriTemplate.parse(full).names();
        if (!declared.equals(parameters.pathNames)) {
            throw new RestClientDefinitionException("The path " + full + " of " + method + " declares "
                    + declared + " but its @PathParam parameters are " + parameters.pathNames);
        }
        Produces produces = method.getAnnotation(Produces.class);
        if (produces == null) produces = firstAnnotation(type, Produces.class);
        Consumes consumes = method.getAnnotation(Consumes.class);
        if (consumes == null) consumes = firstAnnotation(type, Consumes.class);
        String accept = produces == null || produces.value().length == 0
                ? MediaType.APPLICATION_JSON : String.join(", ", produces.value());
        String contentType = consumes == null || consumes.value().length == 0
                ? MediaType.APPLICATION_JSON : consumes.value()[0].split(",")[0].trim();
        MediaType mediaType;
        try {
            mediaType = MediaType.valueOf(contentType);
        } catch (IllegalArgumentException invalid) {
            throw new RestClientDefinitionException("The media type " + contentType + " of " + method + " is invalid");
        }
        HeaderSpec[] methodHeaders = headers(type, method.getAnnotationsByType(ClientHeaderParam.class), method.getName());
        Map<String, HeaderSpec> merged = new LinkedHashMap<>();
        for (HeaderSpec spec : interfaceHeaders) merged.put(spec.name.toLowerCase(java.util.Locale.ROOT), spec);
        for (HeaderSpec spec : methodHeaders) merged.put(spec.name.toLowerCase(java.util.Locale.ROOT), spec);
        return new RestMethod(method, kind, http, full, parameters.params, parameters.entityIndex, accept, mediaType,
                merged.values().toArray(new HeaderSpec[0]), resultRaw, resultType, subresource, index);
    }

    private static Type typeArgument(Type generic) {
        if (generic instanceof ParameterizedType parameterized && parameterized.getActualTypeArguments().length == 1) {
            return parameterized.getActualTypeArguments()[0];
        }
        return Object.class;
    }

    static Class<?> raw(Type type) {
        if (type instanceof Class<?> clazz) return clazz;
        if (type instanceof ParameterizedType parameterized) return raw(parameterized.getRawType());
        if (type instanceof GenericArrayType array) return java.lang.reflect.Array.newInstance(raw(array.getGenericComponentType()), 0).getClass();
        if (type instanceof java.lang.reflect.WildcardType wildcard) return raw(wildcard.getUpperBounds()[0]);
        if (type instanceof java.lang.reflect.TypeVariable<?> variable) return raw(variable.getBounds()[0]);
        return Object.class;
    }

    private record Parameters(Param[] params, int entityIndex, Set<String> pathNames) {}

    private Parameters parameters(Method method) {
        java.lang.reflect.Parameter[] declared = method.getParameters();
        Type[] generics = method.getGenericParameterTypes();
        Param[] params = new Param[declared.length];
        Set<String> pathNames = new LinkedHashSet<>();
        int entity = -1;
        for (int i = 0; i < declared.length; i++) {
            Annotation[] annotations = declared[i].getAnnotations();
            Param param = param(declared[i].getType(), generics[i], annotations, pathNames);
            if (param == null) {
                if (entity >= 0) {
                    throw new RestClientDefinitionException("The method " + method + " has more than one entity parameter");
                }
                entity = i;
                param = new Param(ParamKind.ENTITY, null, declared[i].getType(), generics[i], annotations, null);
            }
            params[i] = param;
        }
        return new Parameters(params, entity, pathNames);
    }

    private static Param param(Class<?> raw, Type generic, Annotation[] annotations, Set<String> pathNames) {
        for (Annotation annotation : annotations) {
            if (annotation instanceof PathParam path) {
                pathNames.add(path.value());
                return new Param(ParamKind.PATH, path.value(), raw, generic, annotations, null);
            }
            if (annotation instanceof QueryParam query) return new Param(ParamKind.QUERY, query.value(), raw, generic, annotations, null);
            if (annotation instanceof HeaderParam header) return new Param(ParamKind.HEADER, header.value(), raw, generic, annotations, null);
            if (annotation instanceof CookieParam cookie) return new Param(ParamKind.COOKIE, cookie.value(), raw, generic, annotations, null);
            if (annotation instanceof MatrixParam matrix) return new Param(ParamKind.MATRIX, matrix.value(), raw, generic, annotations, null);
            if (annotation instanceof FormParam form) return new Param(ParamKind.FORM, form.value(), raw, generic, annotations, null);
            if (annotation instanceof BeanParam) return new Param(ParamKind.BEAN, null, raw, generic, annotations, bean(raw, pathNames));
        }
        return null;
    }

    private static Bean bean(Class<?> type, Set<String> pathNames) {
        Bean bean = new Bean();
        for (Class<?> level = type; level != null && level != Object.class; level = level.getSuperclass()) {
            for (Field field : level.getDeclaredFields()) {
                Param member = param(field.getType(), field.getGenericType(), field.getAnnotations(), pathNames);
                if (member == null) continue;
                if (!field.trySetAccessible()) field = null;
                Method getter = field == null || !Modifier.isPublic(field.getModifiers()) ? getter(type, memberName(member, field)) : null;
                bean.members.add(new Member(member, field, getter));
            }
        }
        return bean;
    }

    private static String memberName(Param member, Field field) {
        return field == null ? member.name : field.getName();
    }

    private static Method getter(Class<?> type, String name) {
        if (name == null || name.isEmpty()) return null;
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String prefix : new String[] {"get", "is"}) {
            try {
                return type.getMethod(prefix + suffix);
            } catch (NoSuchMethodException absent) {
                // Try the next form.
            }
        }
        return null;
    }

    private HeaderSpec[] headers(Class<?> owner, ClientHeaderParam[] annotations, String where) {
        List<HeaderSpec> specs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ClientHeaderParam annotation : annotations) {
            String name = annotation.name();
            if (!seen.add(name.toLowerCase(java.util.Locale.ROOT))) {
                throw new RestClientDefinitionException("The header " + name + " is declared more than once on " + where);
            }
            String[] values = annotation.value();
            boolean computed = false;
            for (String value : values) computed |= value.length() > 1 && value.startsWith("{") && value.endsWith("}");
            if (computed && values.length > 1) {
                throw new RestClientDefinitionException("The header " + name + " on " + where
                        + " mixes a computed value with others");
            }
            if (!computed) {
                specs.add(new HeaderSpec(name, values, annotation.required(), null, false, false));
                continue;
            }
            String reference = values[0].substring(1, values[0].length() - 1).trim();
            Method compute = compute(owner, reference, name);
            Class<?>[] types = compute.getParameterTypes();
            boolean needsName = types.length > 0 && types[0] == String.class;
            boolean needsContext = types.length > 0 && types[types.length - 1] == ClientRequestContext.class;
            specs.add(new HeaderSpec(name, values, annotation.required(), compute, needsName, needsContext));
        }
        return specs.toArray(new HeaderSpec[0]);
    }

    private Method compute(Class<?> owner, String reference, String header) {
        Class<?> holder = owner;
        String name = reference;
        int dot = reference.lastIndexOf('.');
        if (dot > 0) {
            name = reference.substring(dot + 1);
            try {
                holder = Class.forName(reference.substring(0, dot), false, owner.getClassLoader());
            } catch (ClassNotFoundException missing) {
                throw new RestClientDefinitionException("The compute method class of the header " + header
                        + " cannot be found: " + reference);
            }
        }
        Method found = null;
        for (Method candidate : holder.getMethods()) {
            if (!candidate.getName().equals(name)) continue;
            if (holder == owner && Modifier.isStatic(candidate.getModifiers()) == false && !candidate.isDefault()) continue;
            if (holder != owner && !Modifier.isStatic(candidate.getModifiers())) continue;
            if (validCompute(candidate)) {
                found = candidate;
                break;
            }
        }
        if (found == null) {
            throw new RestClientDefinitionException("The header " + header + " names the compute method " + reference
                    + ", which does not exist or has an invalid signature");
        }
        return found;
    }

    private static boolean validCompute(Method method) {
        Class<?> result = method.getReturnType();
        if (result != String.class && result != String[].class) return false;
        Class<?>[] types = method.getParameterTypes();
        return switch (types.length) {
            case 0 -> true;
            case 1 -> types[0] == String.class || types[0] == ClientRequestContext.class;
            case 2 -> types[0] == String.class && types[1] == ClientRequestContext.class;
            default -> false;
        };
    }
}
