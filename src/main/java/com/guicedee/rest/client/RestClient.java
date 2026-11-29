package com.guicedee.rest.client;

import tools.jackson.databind.ObjectMapper;
import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import io.smallrye.mutiny.Uni;
import io.opentelemetry.api.trace.Span;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.client.HttpRequest;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.codec.BodyCodec;
import lombok.AccessLevel;
import lombok.Getter;
import org.apache.logging.log4j.LogManager;

import java.lang.reflect.Type;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.guicedee.modules.services.jsonrepresentation.ObjectBinderKeys.DefaultObjectMapper;

/**
 * Injectable REST client wrapping a Vert.x {@link WebClient}, fully configured
 * from {@link Endpoint} annotation metadata (URL, HTTP method, security, options).
 * <p>
 * All configuration — URL, method, headers, authentication, timeouts — is driven
 * entirely by the annotation. Callers only need {@link #send()} or {@link #publish(Object)}.
 * <p>
 * Returns {@link Uni}{@code <Receive>} directly — 2xx yields the deserialized body,
 * non-2xx and transport errors surface as {@code Uni.failure(}{@link RestClientException}{@code )}.
 * <p>
 * Supports path parameters using {@code {paramName}} placeholders in the endpoint URL.
 * Use {@link #pathParam(String, String)} for a fluent builder, or pass a {@code Map} to the
 * {@code send}/{@code publish} overloads.
 *
 * <pre>{@code
 * // Simple endpoint (no path params)
 * @Endpoint(url = "https://api.example.com/users", method = "POST",
 *           security = @EndpointSecurity(value = SecurityType.Bearer, token = "${API_TOKEN}"))
 * @Named("create-user")
 * private RestClient<CreateUserRequest, UserResponse> createClient;
 *
 * createClient.send(newUser)
 *             .subscribe().with(user -> log.info("Created: {}", user),
 *                               err  -> log.error("Failed", err));
 *
 * // Endpoint with path parameters
 * @Endpoint(url = "https://api.example.com/users/{userId}/orders/{orderId}", method = "GET")
 * @Named("get-order")
 * private RestClient<Void, OrderResponse> orderClient;
 *
 * orderClient.pathParam("userId", "123")
 *            .pathParam("orderId", "456")
 *            .send();
 * }</pre>
 *
 * @param <Send>    the request body type
 * @param <Receive> the response body type
 */
@Getter
public class RestClient<Send, Receive> {
    private final WebClient webClient;
    private final Endpoint endpoint;
    private final String endpointName;
    private final String baseUrl;
    private final Type sendType;
    private final Type receiveType;
    private final Class<Receive> receiveClass;

    @Getter(AccessLevel.NONE)
    private final String method;

    private final HttpMethod defaultMethod;

    @Getter(AccessLevel.NONE)
    private final Exchange<Send, Receive> exchange;

    private static final class VertxLog {
        private static final org.apache.logging.log4j.Logger INSTANCE = LogManager.getLogger(RestClient.class);
    }

    @FunctionalInterface
    private interface Exchange<S, R> {
        Uni<R> send(S body, Map<String, String> headers, Map<String, String> query, Map<String, String> path);
    }

    @SuppressWarnings("unchecked")
    public RestClient(
            WebClient webClient,
            Endpoint endpoint,
            String endpointName,
            String baseUrl,
            Type sendType,
            Type receiveType,
            Class<?> receiveClass) {
        this.webClient = webClient;
        this.endpoint =
                com.guicedee.rest.client.implementations.RestClientRegistry.wrapEndpoint(endpoint, endpointName);
        this.endpointName = endpointName;
        this.baseUrl = baseUrl;
        this.sendType = sendType;
        this.receiveType = receiveType;
        this.receiveClass = receiveClass != null ? (Class<Receive>) receiveClass : (Class<Receive>) Object.class;
        this.defaultMethod = HttpMethod.valueOf(this.endpoint.method());
        this.method = defaultMethod.name();
        this.exchange = this::sendVertx;
    }

    private RestClient(
            RestClientTransport transport,
            ObjectMapper mapper,
            String endpointName,
            String url,
            String method,
            Type sendType,
            Type receiveType,
            Class<Receive> receiveClass,
            RestClientTransport.Options options) {
        this.webClient = null;
        this.endpoint = null;
        this.endpointName = Objects.requireNonNull(endpointName);
        this.baseUrl = Objects.requireNonNull(url);
        this.method = Objects.requireNonNull(method);
        this.defaultMethod = null;
        this.sendType = sendType;
        this.receiveType = Objects.requireNonNull(receiveType);
        this.receiveClass = Objects.requireNonNull(receiveClass);
        Objects.requireNonNull(transport);
        Objects.requireNonNull(mapper);
        Objects.requireNonNull(options);
        String typeName = receiveClass.getName();
        if (receiveClass == Object.class
                || typeName.equals("io.vertx.core.buffer.Buffer")
                || typeName.equals("io.vertx.core.json.JsonObject")
                || typeName.equals("io.vertx.core.json.JsonArray")) {
            throw new IllegalArgumentException("Transport client requires a portable response type: " + typeName);
        }
        this.exchange =
                (body, headers, query, path) -> sendThrough(transport, mapper, options, body, headers, query, path);
    }

    /** Creates a client with an explicit mapper and transport. Authentication can be supplied in request headers. */
    public static <S, R> RestClient<S, R> usingTransport(
            RestClientTransport transport,
            ObjectMapper mapper,
            String endpointName,
            String url,
            String method,
            Type sendType,
            Type receiveType,
            Class<R> receiveClass,
            RestClientTransport.Options options) {
        return new RestClient<>(
                transport, mapper, endpointName, url, method, sendType, receiveType, receiveClass, options);
    }

    public HttpMethod getDefaultMethod() {
        return defaultMethod == null ? HttpMethod.valueOf(method) : defaultMethod;
    }

    //
    // Public API
    //

    /**
     * Begins building a request with path parameters.
     * <p>
     * Path parameters are placeholders in the endpoint URL enclosed in braces,
     * e.g. {@code {userId}}. Each call to {@code pathParam} replaces the
     * corresponding placeholder.
     *
     * <pre>{@code
     * // @Endpoint(url = "https://api.example.com/users/{userId}", method = "GET")
     * userClient.pathParam("userId", "42").send();
     * }</pre>
     *
     * @param name — the path parameter name (without braces)
     * @param value the value to substitute
     * @return a {@link RequestBuilder} for chaining further parameters and sending
     */
    public RequestBuilder pathParam(String name, String value) {
        return new RequestBuilder().pathParam(name, value);
    }

    /**
     * Sends a request with no body using the method and URL from the annotation.
     *
     * @return a {@code Uni<Receive>} with the deserialized response body
     */
    public Uni<Receive> send() {
        return doSend(null, null, null, null);
    }

    /**
     * Sends a request with a typed body using the method and URL from the annotation.
     *
     * @param body the request body
     * @return a {@code Uni<Receive>} with the deserialized response body
     */
    public Uni<Receive> send(Send body) {
        return doSend(body, null, null, null);
    }

    /**
     * Sends a request with a typed body and additional headers/query parameters.
     *
     * @param body        the request body (may be {@code null})
     * @param headers     additional headers (may be {@code null})
     * @param queryParams additional query parameters (may be {@code null})
     * @return a {@code Uni<Receive>} with the deserialized response body
     */
    public Uni<Receive> send(Send body, Map<String, String> headers, Map<String, String> queryParams) {
        return doSend(body, headers, queryParams, null);
    }

    /**
     * Sends a request with path parameters substituted into the endpoint URL.
     *
     * @param body       the request body (may be {@code null})
     * @param pathParams path parameter values keyed by placeholder name (without braces)
     * @return a {@code Uni<Receive>} with the deserialized response body
     */
    public Uni<Receive> send(
            Send body, Map<String, String> pathParams, Map<String, String> headers, Map<String, String> queryParams) {
        return doSend(body, headers, queryParams, pathParams);
    }

    /**
     * Publishes a body (fire-and-forget) using the method and URL from the annotation.
     *
     * @param body the request body
     * @return a {@code Uni<Void>} that completes when the request finishes
     */
    public Uni<Void> publish(Send body) {
        return doSend(body, null, null, null).replaceWithVoid();
    }

    /**
     * Fluent request builder for setting path parameters, headers, and query
     * parameters before sending.
     * <p>
     * Obtain an instance via {@link RestClient#pathParam(String, String)}.
     */
    public class RequestBuilder {
        private final Map<String, String> pathParams = new LinkedHashMap<>();
        private Map<String, String> headers;
        private Map<String, String> queryParams;

        /**
         * Sets a path parameter value.
         *
         * @param name — the placeholder name (without braces)
         * @param value the substitution value
         * @return this builder
         */
        public RequestBuilder pathParam(String name, String value) {
            pathParams.put(name, value);
            return this;
        }

        /**
         * Sets additional headers for this request.
         *
         * @param headers header name-value pairs
         * @return this builder
         */
        public RequestBuilder headers(Map<String, String> headers) {
            this.headers = headers;
            return this;
        }

        /**
         * Sets additional query parameters for this request.
         *
         * @param queryParams query parameter name-value pairs
         * @return this builder
         */
        public RequestBuilder queryParams(Map<String, String> queryParams) {
            this.queryParams = queryParams;
            return this;
        }

        /**
         * Sends the request with no body.
         *
         * @return a {@code Uni<Receive>} with the deserialized response body
         */
        public Uni<Receive> send() {
            return doSend(null, headers, queryParams, pathParams);
        }

        /**
         * Sends the request with a typed body.
         *
         * @param body the request body
         * @return a {@code Uni<Receive>} with the deserialized response body
         */
        public Uni<Receive> send(Send body) {
            return doSend(body, headers, queryParams, pathParams);
        }

        /**
         * Publishes a body (fire-and-forget).
         *
         * @param body the request body
         * @return a {@code Uni<Void>} that completes when the request finishes
         */
        public Uni<Void> publish(Send body) {
            return doSend(body, headers, queryParams, pathParams).replaceWithVoid();
        }
    }

    //
    // Internal — single execution path
    //

    private Uni<Receive> doSend(
            Send body, Map<String, String> headers, Map<String, String> queryParams, Map<String, String> pathParams) {
        return Uni.createFrom().deferred(() -> exchange.send(body, headers, queryParams, pathParams));
    }

    @SuppressWarnings("unchecked")
    private Uni<Receive> sendVertx(
            Send body, Map<String, String> headers, Map<String, String> queryParams, Map<String, String> pathParams) {
        String resolvedUrl = resolvePathParams(baseUrl, pathParams);
        AtomicReference<Span> spanRef = new AtomicReference<>();
        try {
            var target = RestClientTarget.parse(resolvedUrl, endpoint.options().ssl());
            HttpRequest<Buffer> raw = webClient.request(defaultMethod, target.port(), target.host(), target.path());
            raw.ssl(target.tls());
            final Span span = GuicedTelemetry.startClientSpan(defaultMethod.name(), resolvedUrl);
            spanRef.set(span);
            try (var ignored = GuicedTelemetry.makeCurrent(span)) {
                GuicedTelemetry.inject(raw.headers());
            }

            ObjectMapper objectMapper = IGuiceContext.get(DefaultObjectMapper);

            // Always receive as buffer — we deserialize with DefaultObjectMapper in the response chain
            HttpRequest<Buffer> request = raw.as(BodyCodec.buffer());

            // Timeouts
            EndpointOptions opts = endpoint.options();
            if (opts.connectTimeout() > 0) request.connectTimeout(opts.connectTimeout());
            if (opts.idleTimeout() > 0) request.idleTimeout(opts.idleTimeout());
            if (opts.readTimeout() > 0) request.timeout(opts.readTimeout());

            // Default headers
            if (!opts.defaultAccept().isEmpty()) request.putHeader("Accept", opts.defaultAccept());
            if (!opts.defaultContentType().isEmpty()) request.putHeader("Content-Type", opts.defaultContentType());

            // Follow redirects
            request.followRedirects(opts.followRedirects());

            // Authentication
            applyAuthentication(request);

            target.forEachQuery(request::addQueryParam);

            // Additional query params / headers
            if (queryParams != null) queryParams.forEach(request::addQueryParam);
            if (headers != null) headers.forEach(request::putHeader);

            // Dispatch — serialize body with DefaultObjectMapper
            Future<HttpResponse<Buffer>> vertxFuture;
            if (body != null) {
                Buffer buffer;
                if (body instanceof byte[] rawBytes) {
                    // Send raw bytes directly without JSON encoding
                    buffer = Buffer.buffer(rawBytes);
                    if (!opts.defaultContentType().isEmpty()) {
                        request.putHeader("Content-Type", opts.defaultContentType());
                    } else {
                        request.putHeader("Content-Type", "application/octet-stream");
                    }
                } else {
                    byte[] jsonBytes = RestClientPayload.encode(objectMapper, body);
                    buffer = Buffer.buffer(jsonBytes);
                    if (!opts.defaultContentType().isEmpty()) {
                        request.putHeader("Content-Type", opts.defaultContentType());
                    } else {
                        request.putHeader("Content-Type", "application/json");
                    }
                }
                vertxFuture = request.sendBuffer(buffer);
            } else {
                vertxFuture = request.send();
            }

            return GuicedTelemetry.finish(
                    span,
                    Uni.createFrom()
                            .completionStage(vertxFuture.toCompletionStage())
                            .map(resp -> {
                                int status = resp.statusCode();
                                span.setAttribute("http.response.status_code", status);
                                Buffer response = resp.body();
                                return RestClientPayload.response(
                                        status,
                                        resp.statusMessage(),
                                        receiveClass,
                                        () -> response == null ? null : response.toString(),
                                        () -> {
                                            if (response == null || response.length() == 0) return null;
                                            if (receiveClass == String.class) return (Receive) response.toString();
                                            if (receiveClass == byte[].class) return (Receive) response.getBytes();
                                            if (receiveClass == io.vertx.core.json.JsonObject.class)
                                                return (Receive) response.toJsonObject();
                                            if (receiveClass == io.vertx.core.json.JsonArray.class)
                                                return (Receive) response.toJsonArray();
                                            if (receiveClass == Void.class || receiveClass == Object.class)
                                                return (Receive) response;
                                            return RestClientPayload.decode(
                                                    objectMapper, response.getBytes(), receiveType, receiveClass);
                                        });
                            })
                            .onFailure()
                            .transform(err -> {
                                if (err instanceof RestClientException rce) {
                                    VertxLog.INSTANCE.warn(
                                            "[{}] REST {} {} returned {}",
                                            endpointName,
                                            defaultMethod,
                                            resolvedUrl,
                                            rce.getStatusCode());
                                    return rce;
                                }
                                VertxLog.INSTANCE.error(
                                        "[{}] REST {} {} failed: {}",
                                        endpointName,
                                        defaultMethod,
                                        resolvedUrl,
                                        err.getMessage(),
                                        err);
                                return new RestClientException(
                                        "[" + endpointName + "] REST " + defaultMethod + " " + resolvedUrl + " failed: "
                                                + err.getMessage(),
                                        err);
                            }));
        } catch (Exception e) {
            GuicedTelemetry.end(spanRef.get(), e);
            VertxLog.INSTANCE.error(
                    "[{}] Error preparing REST request {} {}: {}",
                    endpointName,
                    method,
                    resolvedUrl,
                    e.getMessage(),
                    e);
            return Uni.createFrom().failure(preparationFailure(resolvedUrl, e));
        }
    }

    private Uni<Receive> sendThrough(
            RestClientTransport transport,
            ObjectMapper mapper,
            RestClientTransport.Options options,
            Send body,
            Map<String, String> headers,
            Map<String, String> query,
            Map<String, String> path) {
        String url = resolvePathParams(baseUrl, path);
        try {
            var target = RestClientTarget.parse(url, options.forceTls());
            var queryParameters = new ArrayList<RestClientTransport.Parameter>();
            target.forEachQuery((name, value) -> queryParameters.add(new RestClientTransport.Parameter(name, value)));
            if (query != null)
                query.forEach((name, value) -> queryParameters.add(new RestClientTransport.Parameter(name, value)));
            Map<String, String> requestHeaders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (!options.accept().isEmpty()) requestHeaders.put("Accept", options.accept());
            if (!options.contentType().isEmpty()) requestHeaders.put("Content-Type", options.contentType());
            if (headers != null) requestHeaders.putAll(headers);
            byte[] payload = null;
            if (body != null) {
                payload = RestClientPayload.encode(mapper, body);
                String contentType = body instanceof byte[] ? "application/octet-stream" : "application/json";
                requestHeaders.put(
                        "Content-Type", options.contentType().isEmpty() ? contentType : options.contentType());
            }
            var request = new RestClientTransport.Request(
                    method,
                    target.host(),
                    target.port(),
                    target.tls(),
                    target.path(),
                    List.copyOf(queryParameters),
                    Map.copyOf(requestHeaders),
                    payload,
                    options.timeoutMillis());
            return RestClientRedirects.exchange(transport, request, options)
                    .map(response -> RestClientPayload.response(
                            response.status(),
                            response.statusMessage(),
                            receiveClass,
                            () -> response.body() == null ? null : new String(response.body(), StandardCharsets.UTF_8),
                            () -> response.body() == null || response.body().length == 0 || receiveClass == Void.class
                                    ? null
                                    : RestClientPayload.decode(mapper, response.body(), receiveType, receiveClass)))
                    .onFailure()
                    .transform(error -> error instanceof RestClientException
                            ? error
                            : new RestClientException(
                                    "[" + endpointName + "] REST " + method + " " + url + " failed: "
                                            + error.getMessage(),
                                    error));
        } catch (Exception error) {
            return Uni.createFrom().failure(preparationFailure(url, error));
        }
    }

    private RestClientException preparationFailure(String url, Exception error) {
        return new RestClientException(
                "[" + endpointName + "] Error preparing REST request " + method + " " + url + ": " + error.getMessage(),
                error);
    }

    //
    // Authentication
    //

    private void applyAuthentication(HttpRequest<?> request) {
        EndpointSecurity security = endpoint.security();
        if (security == null) return;

        switch (security.value()) {
            case Bearer, JWT -> {
                String token = security.token();
                if (token != null && !token.isEmpty()) request.bearerTokenAuthentication(token);
            }
            case Basic -> {
                String username = security.username();
                String password = security.password();
                if (username != null && !username.isEmpty())
                    request.basicAuthentication(username, password != null ? password : "");
            }
            case ApiKey -> {
                String apiKey = security.apiKey();
                if (apiKey != null && !apiKey.isEmpty()) request.putHeader(security.apiKeyHeader(), apiKey);
            }
            case OAuth2 -> {
                String token = OAuth2TokenManager.getToken(endpointName, security);
                if (token != null && !token.isEmpty()) request.bearerTokenAuthentication(token);
            }
            case MutualTLS -> {
                // mTLS is configured at WebClientOptions level (client cert on the SSL context),
                // no per-request header needed
            }
            default -> {
                /* None */
            }
        }
    }

    //
    // Helpers
    //

    /**
     * Replaces {@code {paramName}} placeholders in the URL with URL-encoded values.
     * <p>
     * Each value is percent-encoded (RFC 3986) so that characters such as spaces,
     * slashes, and other reserved characters are safe for use in URL path segments.
     *
     * @param url        the URL template containing placeholders
     * @param pathParams the parameter values (may be {@code null} or empty)
     * @return the URL with all placeholders resolved and values encoded
     * @throws IllegalArgumentException if any placeholder has no corresponding value
     */
    static String resolvePathParams(String url, Map<String, String> pathParams) {
        if (url == null || !url.contains("{")) return url;
        if (pathParams == null || pathParams.isEmpty()) return url;

        String resolved = url;
        for (var entry : pathParams.entrySet()) {
            String encoded =
                    URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8).replace("+", "%20");
            resolved = resolved.replace("{" + entry.getKey() + "}", encoded);
        }

        // Check for unresolved placeholders
        int openBrace = resolved.indexOf('{');
        if (openBrace >= 0) {
            int closeBrace = resolved.indexOf('}', openBrace);
            if (closeBrace > openBrace) {
                String missing = resolved.substring(openBrace + 1, closeBrace);
                throw new IllegalArgumentException("Unresolved path parameter '{" + missing + "}' in URL: " + url);
            }
        }

        return resolved;
    }

    public static String resolveEnvPlaceholder(String value) {
        if (value == null || value.isEmpty()) return value;
        return com.guicedee.client.Environment.resolveAnnotationValue(value);
    }
}
