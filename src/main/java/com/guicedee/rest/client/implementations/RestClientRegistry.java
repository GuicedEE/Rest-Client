package com.guicedee.rest.client.implementations;

import com.guicedee.client.utils.ClassLoading;
import com.guicedee.client.utils.Discovery;

import com.google.inject.name.Named;
import com.guicedee.client.IGuiceContext;
import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Static registry that discovers {@link Endpoint}-annotated fields and maintains
 * the endpoint metadata required for {@link RestClient} creation.
 * <p>
 * Binding names are resolved from the {@code @Named} annotation on the field.
 */
@Log4j2
public class RestClientRegistry {
    @Getter
    private static final Map<String, Endpoint> endpointDefinitions = new ConcurrentHashMap<>();

    @Getter
    private static final Map<String, Type> endpointSendTypes = new ConcurrentHashMap<>();

    @Getter
    private static final Map<String, Type> endpointReceiveTypes = new ConcurrentHashMap<>();

    @Getter
    private static final Map<String, Class<?>> endpointReceiveClasses = new ConcurrentHashMap<>();

    @Getter
    private static final Map<String, String> endpointBaseUrls = new ConcurrentHashMap<>();

    /**
     * Full generic field type per endpoint (e.g. {@code RestClient<String, String>}) for TypeLiteral binding.
     */
    @Getter
    private static final Map<String, Type> endpointFieldTypes = new ConcurrentHashMap<>();

    private static volatile boolean scanned = false;

    private RestClientRegistry() {}

    public static synchronized void scanAndRegisterEndpoints() {
        if (scanned) return;
        scanned = true;

        log.debug("Scanning for @Endpoint-annotated RestClient fields");

        var classesWithFieldAnnotation = Discovery.classesWithFieldAnnotation(Endpoint.class);

        int count = 0;
        for (var classInfo : classesWithFieldAnnotation) {
            try {
                Class<?> clazz = classInfo;
                for (Field field : clazz.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) continue;
                    if (!RestClient.class.isAssignableFrom(field.getType())) continue;

                    Endpoint endpointAnnotation = field.getAnnotation(Endpoint.class);
                    if (endpointAnnotation == null) continue;

                    String bindingName = resolveBindingName(field);
                    if (endpointDefinitions.containsKey(bindingName)) {
                        log.debug(
                                "Endpoint '{}' already registered, skipping duplicate on {}.{}",
                                bindingName,
                                clazz.getName(),
                                field.getName());
                        continue;
                    }

                    Endpoint wrapped = wrapEndpoint(endpointAnnotation, bindingName);
                    String resolvedUrl = resolveConfiguredUrl(wrapped.url());

                    // If the URL is relative (starts with /), look for a package-level @Endpoint
                    // on the closest enclosing package-info.java and prepend its base URL
                    if (resolvedUrl.startsWith("/")) {
                        String packageBaseUrl = resolvePackageBaseUrl(clazz);
                        if (packageBaseUrl != null && !packageBaseUrl.isEmpty()) {
                            // Strip trailing slash from base URL to avoid double slashes
                            if (packageBaseUrl.endsWith("/")) {
                                packageBaseUrl = packageBaseUrl.substring(0, packageBaseUrl.length() - 1);
                            }
                            resolvedUrl = packageBaseUrl + resolvedUrl;
                            log.trace("Resolved relative URL using package-level @Endpoint: {}", resolvedUrl);
                        }
                    }

                    Type[] typeArgs = extractTypeArguments(field);
                    Type sendType = typeArgs[0];
                    Type receiveType = typeArgs[1];
                    Class<?> receiveClass = toRawClass(receiveType);

                    endpointDefinitions.put(bindingName, wrapped);
                    endpointBaseUrls.put(bindingName, resolvedUrl);
                    endpointFieldTypes.put(bindingName, field.getGenericType());
                    endpointSendTypes.put(bindingName, sendType);
                    endpointReceiveTypes.put(bindingName, receiveType);
                    endpointReceiveClasses.put(bindingName, receiveClass);

                    count++;
                    log.trace(
                            "Registered REST endpoint: '{}' -> {} [Send={}, Receive={}] (field: {}.{})",
                            bindingName,
                            resolvedUrl,
                            sendType.getTypeName(),
                            receiveType.getTypeName(),
                            clazz.getSimpleName(),
                            field.getName());
                }
            } catch (Exception e) {
                log.error("Error scanning class {} for @Endpoint fields", classInfo.getName(), e);
            }
        }

        log.info("Registered {} REST client endpoint(s)", count);
    }

    public static synchronized void reset() {
        endpointDefinitions.clear();
        endpointSendTypes.clear();
        endpointReceiveTypes.clear();
        endpointReceiveClasses.clear();
        endpointBaseUrls.clear();
        endpointFieldTypes.clear();
        scanned = false;
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Annotation wrapping (environment variable resolution)
    // ──────────────────────────────────────────────────────────────────────────

    private interface ResolvedEndpoint extends Endpoint {}

    private interface ResolvedSecurity extends EndpointSecurity {}

    /** Applies normal endpoint overrides and annotation text resolution once. */
    public static Endpoint wrapEndpoint(Endpoint source, String bindingName) {
        if (source instanceof ResolvedEndpoint) return source;
        return new ResolvedEndpoint() {
            @Override
            public Class<? extends Annotation> annotationType() {
                return Endpoint.class;
            }

            @Override
            public String url() {
                return resolveEnv("REST_CLIENT_URL_" + bindingName, source.url());
            }

            @Override
            public String method() {
                return resolveEnv("REST_CLIENT_METHOD_" + bindingName, source.method());
            }

            @Override
            public Protocol protocol() {
                String proto = resolveEnv(
                        "REST_CLIENT_PROTOCOL_" + bindingName, source.protocol().name());
                try {
                    return Protocol.valueOf(proto);
                } catch (IllegalArgumentException e) {
                    return source.protocol();
                }
            }

            @Override
            public EndpointSecurity security() {
                return wrapSecurity(source.security(), bindingName);
            }

            @Override
            public EndpointOptions options() {
                return wrapOptions(source.options(), bindingName);
            }
        };
    }

    /** Resolves raw security annotations; already resolved views retain their values. */
    public static EndpointSecurity wrapSecurity(EndpointSecurity source, String bindingName) {
        if (source == null || source instanceof ResolvedSecurity) return source;
        return new ResolvedSecurity() {
            @Override
            public Class<? extends Annotation> annotationType() {
                return EndpointSecurity.class;
            }

            @Override
            public SecurityType value() {
                String override = resolveEnv(
                        "REST_CLIENT_AUTH_TYPE_" + bindingName, source.value().name());
                try {
                    return SecurityType.valueOf(override);
                } catch (IllegalArgumentException e) {
                    return source.value();
                }
            }

            @Override
            public String token() {
                return resolveEnv("REST_CLIENT_TOKEN_" + bindingName, source.token());
            }

            @Override
            public String username() {
                return resolveEnv("REST_CLIENT_USERNAME_" + bindingName, source.username());
            }

            @Override
            public String password() {
                return resolveEnv("REST_CLIENT_PASSWORD_" + bindingName, source.password());
            }

            @Override
            public String apiKey() {
                return resolveEnv("REST_CLIENT_API_KEY_" + bindingName, source.apiKey());
            }

            @Override
            public String apiKeyHeader() {
                return resolveEnv("REST_CLIENT_API_KEY_HEADER_" + bindingName, source.apiKeyHeader());
            }

            @Override
            public String oauth2TokenUrl() {
                return resolveEnv("REST_CLIENT_OAUTH2_TOKEN_URL_" + bindingName, source.oauth2TokenUrl());
            }

            @Override
            public String oauth2ClientId() {
                return resolveEnv("REST_CLIENT_OAUTH2_CLIENT_ID_" + bindingName, source.oauth2ClientId());
            }

            @Override
            public String oauth2ClientSecret() {
                return resolveEnv("REST_CLIENT_OAUTH2_CLIENT_SECRET_" + bindingName, source.oauth2ClientSecret());
            }

            @Override
            public String oauth2Scopes() {
                return resolveEnv("REST_CLIENT_OAUTH2_SCOPES_" + bindingName, source.oauth2Scopes());
            }

            @Override
            public String oauth2GrantType() {
                return resolveEnv("REST_CLIENT_OAUTH2_GRANT_TYPE_" + bindingName, source.oauth2GrantType());
            }

            @Override
            public String clientCertPath() {
                return resolveEnv("REST_CLIENT_CLIENT_CERT_PATH_" + bindingName, source.clientCertPath());
            }

            @Override
            public String clientCertPassword() {
                return resolveEnv("REST_CLIENT_CLIENT_CERT_PASSWORD_" + bindingName, source.clientCertPassword());
            }

            @Override
            public String clientCertType() {
                return resolveEnv("REST_CLIENT_CLIENT_CERT_TYPE_" + bindingName, source.clientCertType());
            }
        };
    }

    private static EndpointOptions wrapOptions(EndpointOptions source, String bindingName) {
        return new EndpointOptions() {
            @Override
            public Class<? extends Annotation> annotationType() {
                return EndpointOptions.class;
            }

            @Override
            public int connectTimeout() {
                return Integer.parseInt(resolveEnv(
                        "REST_CLIENT_CONNECT_TIMEOUT_" + bindingName, String.valueOf(source.connectTimeout())));
            }

            @Override
            public int idleTimeout() {
                return Integer.parseInt(
                        resolveEnv("REST_CLIENT_IDLE_TIMEOUT_" + bindingName, String.valueOf(source.idleTimeout())));
            }

            @Override
            public int readTimeout() {
                return Integer.parseInt(
                        resolveEnv("REST_CLIENT_READ_TIMEOUT_" + bindingName, String.valueOf(source.readTimeout())));
            }

            @Override
            public boolean trustAll() {
                return Boolean.parseBoolean(
                        resolveEnv("REST_CLIENT_TRUST_ALL_" + bindingName, String.valueOf(source.trustAll())));
            }

            @Override
            public boolean verifyHost() {
                return Boolean.parseBoolean(
                        resolveEnv("REST_CLIENT_VERIFY_HOST_" + bindingName, String.valueOf(source.verifyHost())));
            }

            @Override
            public boolean ssl() {
                return Boolean.parseBoolean(resolveEnv("REST_CLIENT_SSL_" + bindingName, String.valueOf(source.ssl())));
            }

            @Override
            public int maxPoolSize() {
                return Integer.parseInt(
                        resolveEnv("REST_CLIENT_MAX_POOL_SIZE_" + bindingName, String.valueOf(source.maxPoolSize())));
            }

            @Override
            public boolean keepAlive() {
                return Boolean.parseBoolean(
                        resolveEnv("REST_CLIENT_KEEP_ALIVE_" + bindingName, String.valueOf(source.keepAlive())));
            }

            @Override
            public boolean decompression() {
                return Boolean.parseBoolean(
                        resolveEnv("REST_CLIENT_DECOMPRESSION_" + bindingName, String.valueOf(source.decompression())));
            }

            @Override
            public boolean followRedirects() {
                return Boolean.parseBoolean(resolveEnv(
                        "REST_CLIENT_FOLLOW_REDIRECTS_" + bindingName, String.valueOf(source.followRedirects())));
            }

            @Override
            public int maxRedirects() {
                return Integer.parseInt(
                        resolveEnv("REST_CLIENT_MAX_REDIRECTS_" + bindingName, String.valueOf(source.maxRedirects())));
            }

            @Override
            public String defaultContentType() {
                return resolveEnv("REST_CLIENT_CONTENT_TYPE_" + bindingName, source.defaultContentType());
            }

            @Override
            public String defaultAccept() {
                return resolveEnv("REST_CLIENT_ACCEPT_" + bindingName, source.defaultAccept());
            }

            @Override
            public int retryAttempts() {
                return Integer.parseInt(resolveEnv(
                        "REST_CLIENT_RETRY_ATTEMPTS_" + bindingName, String.valueOf(source.retryAttempts())));
            }

            @Override
            public long retryDelay() {
                return Long.parseLong(
                        resolveEnv("REST_CLIENT_RETRY_DELAY_" + bindingName, String.valueOf(source.retryDelay())));
            }

            @Override
            public String userAgent() {
                return resolveEnv("REST_CLIENT_USER_AGENT_" + bindingName, source.userAgent());
            }

            @Override
            public int maxWebSocketFrameSize() {
                return Integer.parseInt(resolveEnv(
                        "REST_CLIENT_MAX_WS_FRAME_SIZE_" + bindingName,
                        String.valueOf(source.maxWebSocketFrameSize())));
            }

            @Override
            public boolean pipelining() {
                return Boolean.parseBoolean(
                        resolveEnv("REST_CLIENT_PIPELINING_" + bindingName, String.valueOf(source.pipelining())));
            }

            @Override
            public int maxWaitQueueSize() {
                return Integer.parseInt(resolveEnv(
                        "REST_CLIENT_MAX_WAIT_QUEUE_SIZE_" + bindingName, String.valueOf(source.maxWaitQueueSize())));
            }
        };
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Utility helpers
    // ──────────────────────────────────────────────────────────────────────────

    /**
     * Resolves the binding name from the {@code @Named} annotation on the field.
     * Falls back to the endpoint URL if no {@code @Named} is present.
     */
    static String resolveBindingName(Field field) {
        Named named = field.getAnnotation(Named.class);
        if (named != null && !named.value().isEmpty()) return named.value();
        Endpoint endpoint = field.getAnnotation(Endpoint.class);
        if (endpoint != null) return endpoint.url();
        return field.getName();
    }

    static String resolveUrl(String value) {
        return resolveConfiguredUrl(RestClient.resolveEnvPlaceholder(value));
    }

    /** Resolves registry routing after configuration resolution, without another bare lookup. */
    static String resolveConfiguredUrl(String resolved) {
        // If value starts with "registry:" or looks like a bare service name (no scheme),
        // attempt resolution via ServiceRegistry (optional module)
        if (resolved != null && (resolved.startsWith("registry:") || isBareServiceName(resolved))) {
            String registryResolved = resolveViaServiceRegistry(resolved);
            if (registryResolved != null) {
                return registryResolved;
            }
        }
        return resolved;
    }

    /**
     * Checks if the value looks like a bare service name (no "://" scheme, no leading "/").
     * e.g. "jwebmp-website", "hello-service" — but NOT "https://..." or "/path"
     */
    private static boolean isBareServiceName(String value) {
        return value != null
                && !value.isEmpty()
                && !value.contains("://")
                && !value.startsWith("/")
                && !value.startsWith("$");
    }

    /**
     * Attempts to resolve a URL via the ServiceRegistry module (optional dependency).
     * Uses reflection to avoid a hard compile-time dependency on com.guicedee.service.registry.
     * Returns null if the module is not available or the service is not found.
     */
    private static String resolveViaServiceRegistry(String value) {
        try {
            Class<?> registryClass = Class.forName("com.guicedee.service.registry.ServiceRegistry");
            var resolveMethod = registryClass.getMethod("resolve", String.class);
            String prefixed = value.startsWith("registry:") ? value : "registry:" + value;
            String result = (String) resolveMethod.invoke(null, prefixed);
            if (result != null && !result.equals(prefixed)) {
                log.trace("Resolved URL via ServiceRegistry: '{}' → '{}'", value, result);
                return result;
            }
        } catch (ClassNotFoundException ignored) {
            // service-registry module not on classpath — skip
        } catch (java.util.NoSuchElementException ignored) {
            // Service name not found in registry — fall through to use original value
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof java.util.NoSuchElementException) {
                // Service name not found in registry — fall through
            } else {
                log.warn(
                        "Error resolving via ServiceRegistry: {}",
                        e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
            }
        } catch (Exception e) {
            log.warn("ServiceRegistry resolution unavailable: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Walks up the package hierarchy of the given class looking for a
     * {@code package-info.java} annotated with {@code @Endpoint}.
     * Returns the resolved base URL from the closest matching package, or {@code null}.
     * <p>
     * Uses ClassGraph's scan result to reliably find package-level annotations
     * even when the package-info class hasn't been loaded by the classloader yet.
     */
    private static String resolvePackageBaseUrl(Class<?> clazz) {
        String packageName = clazz.getPackageName();
        var scanResult = Discovery.scanResult();

        while (!packageName.isEmpty()) {
            try {
                if (scanResult == null) {
                    for (Package pkg : Discovery.registeredPackages()) {
                        if (pkg.getName().equals(packageName)) {
                            Endpoint endpoint = pkg.getDeclaredAnnotation(Endpoint.class);
                            if (endpoint != null && !endpoint.url().isEmpty()) return resolveUrl(endpoint.url());
                        }
                    }
                }
                var packageInfo = scanResult == null ? null : scanResult.getPackageInfo(packageName);
                if (packageInfo != null) {
                    var annotationInfo = packageInfo.getDirectAnnotationInfo(Endpoint.class.getName());
                    if (annotationInfo != null) {
                        Object urlValue = annotationInfo.getParameterValues().getValue("url");
                        if (urlValue != null && !urlValue.toString().isEmpty()) {
                            return resolveUrl(urlValue.toString());
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            // Move up one package level
            int lastDot = packageName.lastIndexOf('.');
            if (lastDot < 0) break;
            packageName = packageName.substring(0, lastDot);
        }
        return null;
    }

    private static String resolveEnv(String envKey, String defaultValue) {
        return com.guicedee.client.Environment.getSystemPropertyOrEnvironment(envKey, defaultValue);
    }

    private static Type[] extractTypeArguments(Field field) {
        Type genericType = field.getGenericType();
        if (genericType instanceof ParameterizedType pt) {
            Type[] typeArgs = pt.getActualTypeArguments();
            Type send = typeArgs.length > 0 ? typeArgs[0] : Object.class;
            Type receive = typeArgs.length > 1 ? typeArgs[1] : Object.class;
            return new Type[] {send, receive};
        }
        return new Type[] {Object.class, Object.class};
    }

    static Class<?> toRawClass(Type type) {
        if (type instanceof Class<?> clazz) return clazz;
        if (type instanceof ParameterizedType pt) {
            Type raw = pt.getRawType();
            if (raw instanceof Class<?> clazz) return clazz;
        }
        return Object.class;
    }
}
