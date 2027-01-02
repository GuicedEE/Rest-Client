# Guiced REST Client

[![Build](https://github.com/GuicedEE/Rest-Client/actions/workflows/build.yml/badge.svg)](https://github.com/GuicedEE/Rest-Client/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/com.guicedee/rest-client)](https://github.com/GuicedEE/Rest-Client)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue)](https://www.apache.org/licenses/LICENSE-2.0)

![Java 25+](https://img.shields.io/badge/Java-25%2B-green)
![Guice 7](https://img.shields.io/badge/Guice-7%2B-green)
![Vert.X 5](https://img.shields.io/badge/Vert.x-5%2B-green)

Annotation-driven **REST client** for [Guiced](https://github.com/GuicedEE) applications using the **Vert.x 5 WebClient**.
Declare an `@Endpoint` on any `RestClient<Send, Receive>` field, add `@Named`, and inject — URL, HTTP method, authentication, timeouts, and connection options are all driven from the annotation. Every call returns a `Uni<Receive>` for fully reactive composition.

Built on [Vert.x Web Client](https://vertx.io/docs/vertx-web-client/java/) · [Google Guice](https://github.com/google/guice) · [Mutiny](https://smallrye.io/smallrye-mutiny/) · [Jackson](https://github.com/FasterXML/jackson) · JPMS module `com.guicedee.rest.client` · Java 25+

## 📦 Installation

```xml
<dependency>
  <groupId>com.guicedee</groupId>
  <artifactId>rest-client</artifactId>
</dependency>
```

<details>
<summary>Gradle (Kotlin DSL)</summary>

```kotlin
implementation("com.guicedee:rest-client:2.7.0")
```
</details>

## ✨ Features

- **Zero-boilerplate REST calls** — annotate a field with `@Endpoint` and `@Named`, inject, call `send()` or `publish()`
- **Fully typed** — `RestClient<Send, Receive>` preserves generic types for Jackson (de)serialization, including collections and nested generics
- **Reactive** — every call returns `Uni<Receive>` for non-blocking composition; fire-and-forget via `publish()`
- **Annotation-driven configuration** — URL, HTTP method, protocol version, authentication, timeouts, and connection tuning all declared on the field
- **Multiple authentication strategies** — Bearer/JWT, Basic, and API Key with environment variable placeholders for secrets
- **Path parameters** — `{paramName}` placeholders in URLs with a fluent `pathParam()` builder, URL-encoded per RFC 3986
- **Environment variable overrides** — every annotation attribute can be overridden via `REST_CLIENT_*` environment variables without code changes
- **Package-level `@Endpoint`** — declare shared base URL and options on `package-info.java` for all clients in a package
- **Service Registry integration** — bare service names and `registry:` prefixes auto-resolve from the service registry (optional module, no hard dependency)
- **`RestClientConfigurator` SPI** — hook into WebClient construction for custom SSL, proxy, or other Vert.x options
- **Rich error model** — `RestClientException` carries HTTP status, status message, response body, and cause with `isClientError()` / `isServerError()` / `isTransportError()` helpers
- **Cached WebClients** — one `WebClient` per endpoint name, reused across injections

## 🚀 Quick Start

**Step 1** — Declare a REST client field:

```java
public class UserService {

    @Endpoint(url = "https://api.example.com/users", method = "POST",
              security = @EndpointSecurity(value = SecurityType.Bearer,
                                           token = "${API_TOKEN}"))
    @Named("create-user")
    private RestClient<CreateUserRequest, UserResponse> createUserClient;

    public Uni<UserResponse> createUser(CreateUserRequest request) {
        return createUserClient.send(request);
    }
}
```

**Step 2** — Bootstrap Guiced (endpoints are discovered and bound automatically):

```java
IGuiceContext.registerModuleForScanning.add("my.app");
IGuiceContext.instance();
```

That's it. `RestClientRegistry` discovers the `@Endpoint` field, `RestClientBinder` creates the Guice binding, and the `RestClient` is ready for injection.

> **Note:** Only **one** field needs the `@Endpoint` annotation to define the endpoint. After that, any other class can inject the same client using just `@Inject` and `@Named` — no `@Endpoint` required:
>
> ```java
> public class OrderService {
>
>     @Inject
>     @Named("create-user")
>     private RestClient<CreateUserRequest, UserResponse> createUserClient;
> }
> ```

## 📐 Architecture

```mermaid
flowchart TD
    n1["Startup"]
    n2["IGuiceContext.instance()"]
    n1 --> n2
    n3["IGuicePreStartup hooks"]
    n2 --> n3
    n4["RestClientPreStartup<br/>scans for @Endpoint-annotated fields"]
    n3 --> n4
    n5["IGuiceModule hooks"]
    n2 --> n5
    n6["RestClientBinder<br/>binds RestClient instances per @Named endpoint"]
    n5 --> n6
    n7["RestClientRegistry<br/>metadata: URL, types, security, options"]
    n6 --> n7
    n8["WebClient cache<br/>one Vert.x WebClient per endpoint"]
    n6 --> n8
    n9["RestClientConfigurator<br/>SPI for custom WebClientOptions"]
    n6 --> n9
```

### Request lifecycle

```
restClient.send(body)
 → Uni.createFrom().deferred()
   → Resolve path parameters ({param} → value)
   → Parse URI (host, port, path, scheme)
   → Create HttpRequest via WebClient
   → Apply timeouts (connect, idle, read)
   → Apply default headers (Accept, Content-Type)
   → Apply authentication (Bearer / Basic / ApiKey)
   → Apply query params from URI + additional params
   → Serialize body via DefaultObjectMapper → Buffer
   → Send request (sendBuffer / send)
   → Map response:
       2xx → Deserialize body via DefaultObjectMapper → Receive
       non-2xx → RestClientException (status, message, body)
       transport error → RestClientException (cause)
```

## 🛣️ Endpoint Declaration

### Field-level `@Endpoint`

The primary way to declare a REST client — annotate a `RestClient<Send, Receive>` field:

```java
@Endpoint(url = "https://api.example.com/users/{userId}",
          method = "GET",
          options = @EndpointOptions(connectTimeout = 5000, readTimeout = 10000))
@Named("get-user")
private RestClient<Void, UserResponse> getUserClient;
```

### Package-level `@Endpoint`

Declare a shared base URL and default options for all clients in a package via `package-info.java`:

```java
@Endpoint(url = "http://localhost:8080/api",
          options = @EndpointOptions(readTimeout = 1000))
package com.example.api;

import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
```

Field-level URLs that start with `/` are appended to the package-level base URL.

### Binding names

The `@Named` annotation determines the Guice binding key. Once an `@Endpoint` is registered, the client can then be injected by name.

```java
// Inject by name
@Named("create-user")
@Inject
private RestClient<CreateUserRequest, UserResponse> client;

// Or retrieve programmatically
RestClient<?, ?> client = IGuiceContext.get(
    Key.get(RestClient.class, Names.named("create-user")));
```

## 📡 Sending Requests

### Simple send (no body)

```java
Uni<UserResponse> response = client.send();
```

### Send with body

```java
Uni<UserResponse> response = client.send(new CreateUserRequest("Alice"));
```

### Send with headers and query parameters

```java
Uni<UserResponse> response = client.send(
    body,
    Map.of("X-Request-Id", "abc123"),      // headers
    Map.of("page", "1", "limit", "10")     // query params
);
```

### Path parameters

Use `{paramName}` placeholders in the endpoint URL:

```java
@Endpoint(url = "https://api.example.com/users/{userId}/orders/{orderId}",
          method = "GET")
@Named("get-order")
private RestClient<Void, OrderResponse> orderClient;

// Fluent builder
Uni<OrderResponse> response = orderClient
    .pathParam("userId", "123")
    .pathParam("orderId", "456")
    .send();
```

Path parameter values are URL-encoded automatically (RFC 3986). Unresolved placeholders throw `IllegalArgumentException`.

### Fire-and-forget

```java
Uni<Void> done = client.publish(body);
```

### Fluent request builder

Chain path parameters, headers, and query parameters:

```java
Uni<OrderResponse> response = orderClient
    .pathParam("userId", "123")
    .pathParam("orderId", "456")
    .headers(Map.of("X-Correlation-Id", correlationId))
    .queryParams(Map.of("expand", "items"))
    .send();
```

## 📤 Response Handling

### Typed deserialization

Response bodies are deserialized using the `DefaultObjectMapper` (Jackson) based on the `Receive` type parameter:

| Receive type | Behavior |
|---|---|
| `String` | Response body as UTF-8 string |
| `byte[]` | Raw response bytes |
| Any class | Jackson deserialization via full generic type |
| `Void` / `Object` | Raw `Buffer` returned |

### Status code handling

| Status | Behavior |
|---|---|
| 2xx | Deserialized body returned in `Uni` |
| Non-2xx | `Uni.failure(RestClientException)` with status, message, and body |
| Transport error | `Uni.failure(RestClientException)` with cause |

### Error handling

```java
client.send(request)
    .subscribe().with(
        response -> log.info("Success: {}", response),
        err -> {
            if (err instanceof RestClientException rce) {
                if (rce.isClientError()) {
                    log.warn("Client error {}: {}", rce.getStatusCode(), rce.getResponseBody());
                } else if (rce.isServerError()) {
                    log.error("Server error {}: {}", rce.getStatusCode(), rce.getStatusMessage());
                } else if (rce.isTransportError()) {
                    log.error("Connection failed: {}", rce.getMessage());
                }
            }
        }
    );
```

## 🔒 Security

### `@EndpointSecurity`

Authentication is configured via the `security` attribute of `@Endpoint`:

```java
@Endpoint(url = "https://api.example.com/data",
          security = @EndpointSecurity(value = SecurityType.Bearer,
                                       token = "${API_TOKEN}"))
```

### Authentication strategies

| `SecurityType` | Header | Source attributes |
|---|---|---|
| `Bearer` | `Authorization: Bearer <token>` | `token` |
| `JWT` | `Authorization: Bearer <token>` | `token` |
| `Basic` | `Authorization: Basic <base64>` | `username`, `password` |
| `ApiKey` | `<apiKeyHeader>: <apiKey>` | `apiKey`, `apiKeyHeader` (default `X-API-Key`) |
| `None` | *(no authentication)* | — |

### Environment variable placeholders

All credential values support `${VAR_NAME}` syntax, resolved via system properties or environment variables:

```java
@EndpointSecurity(value = SecurityType.Bearer, token = "${API_TOKEN}")
```

```bash
export API_TOKEN=eyJhbGciOiJIUzI1NiIs...
```

### Per-endpoint environment overrides

Security values can also be overridden via naming convention:

| Variable | Purpose |
|---|---|
| `REST_CLIENT_TOKEN_<endpointName>` | Override Bearer/JWT token |
| `REST_CLIENT_USERNAME_<endpointName>` | Override Basic username |
| `REST_CLIENT_PASSWORD_<endpointName>` | Override Basic password |
| `REST_CLIENT_API_KEY_<endpointName>` | Override API key |
| `REST_CLIENT_API_KEY_HEADER_<endpointName>` | Override API key header name |

## ⚙️ Configuration

### `@EndpointOptions`

Connection tuning and behavior options. All timing values are in milliseconds; `0` means "use Vert.x default":

| Attribute | Default | Purpose |
|---|---|---|
| `connectTimeout` | `0` | TCP connect timeout (ms) |
| `idleTimeout` | `0` | Idle connection timeout (ms) |
| `readTimeout` | `0` | Response timeout per request (ms) |
| `trustAll` | `false` | Trust all server certificates (**dev only**) |
| `verifyHost` | `true` | Verify server hostname against certificate |
| `ssl` | `false` | Force SSL/TLS (auto-detected from `https` URLs) |
| `maxPoolSize` | `0` | Max connection pool size |
| `keepAlive` | `true` | TCP keep-alive between requests |
| `decompression` | `true` | Auto-decompress gzip/deflate responses |
| `followRedirects` | `true` | Follow HTTP redirects automatically |
| `maxRedirects` | `0` | Max redirect hops |
| `defaultContentType` | `application/json` | Default `Content-Type` header |
| `defaultAccept` | `application/json` | Default `Accept` header |
| `retryAttempts` | `0` | Retry count on connection failure |
| `retryDelay` | `1000` | Delay between retries (ms) |

```java
@Endpoint(url = "https://slow-api.example.com/data",
          method = "GET",
          options = @EndpointOptions(
              connectTimeout = 5000,
              readTimeout = 30000,
              maxPoolSize = 10,
              retryAttempts = 3,
              retryDelay = 2000
          ))
@Named("slow-api")
private RestClient<Void, DataResponse> slowApiClient;
```

### Environment variable overrides

Every `@EndpointOptions` attribute can be overridden per endpoint via environment variables:

| Variable | Purpose |
|---|---|
| `REST_CLIENT_URL_<name>` | Override endpoint URL |
| `REST_CLIENT_METHOD_<name>` | Override HTTP method |
| `REST_CLIENT_PROTOCOL_<name>` | Override protocol (`HTTP` / `HTTP2`) |
| `REST_CLIENT_CONNECT_TIMEOUT_<name>` | Override connect timeout |
| `REST_CLIENT_IDLE_TIMEOUT_<name>` | Override idle timeout |
| `REST_CLIENT_READ_TIMEOUT_<name>` | Override read timeout |
| `REST_CLIENT_TRUST_ALL_<name>` | Override trust-all flag |
| `REST_CLIENT_VERIFY_HOST_<name>` | Override hostname verification |
| `REST_CLIENT_SSL_<name>` | Override SSL flag |
| `REST_CLIENT_MAX_POOL_SIZE_<name>` | Override connection pool size |
| `REST_CLIENT_KEEP_ALIVE_<name>` | Override keep-alive flag |
| `REST_CLIENT_DECOMPRESSION_<name>` | Override decompression flag |
| `REST_CLIENT_FOLLOW_REDIRECTS_<name>` | Override follow-redirects flag |
| `REST_CLIENT_MAX_REDIRECTS_<name>` | Override max redirect hops |
| `REST_CLIENT_CONTENT_TYPE_<name>` | Override default Content-Type |
| `REST_CLIENT_ACCEPT_<name>` | Override default Accept |
| `REST_CLIENT_RETRY_ATTEMPTS_<name>` | Override retry count |
| `REST_CLIENT_RETRY_DELAY_<name>` | Override retry delay |

Where `<name>` is the `@Named` value of the endpoint.

### HTTP/2

```java
@Endpoint(url = "https://http2-api.example.com/stream",
          method = "GET",
          protocol = Protocol.HTTP2)
@Named("http2-api")
private RestClient<Void, StreamResponse> http2Client;
```

## 🌐 Service Registry Integration

When the `service-registry` module is on the classpath, endpoint URLs are automatically resolved from the registry. No hard dependency is required — resolution uses reflection and gracefully falls back if the module is absent.

### Three URL formats

```java
// 1. Explicit registry: prefix — always resolves from registry
@Endpoint(url = "registry:jwebmp-website")
@Named("jwebmp-api")
private RestClient<Void, Response> client;

// 2. Bare service name — if it matches a registered service, uses registry URL
@Endpoint(url = "jwebmp-website")
@Named("jwebmp-api")
private RestClient<Void, Response> client;

// 3. Full URL — passes through unchanged
@Endpoint(url = "https://api.example.com/v1")
@Named("example-api")
private RestClient<Void, Response> client;
```

### How it works

During endpoint scanning, `RestClientRegistry.resolveUrl()` checks:
1. If the URL starts with `registry:` → resolves via `ServiceRegistry.resolve()`
2. If the URL looks like a bare service name (no `://`, no leading `/`) → tries the registry
3. If the service isn't found in the registry → falls through to use the original value

This means you can use service names directly in `@Endpoint` annotations and the registry handles URL construction, health-aware routing, and environment-specific resolution.

### Installation

Just add both modules — no additional configuration needed:

```xml
<dependency>
  <groupId>com.guicedee</groupId>
  <artifactId>service-registry</artifactId>
</dependency>
<dependency>
  <groupId>com.guicedee</groupId>
  <artifactId>rest-client</artifactId>
</dependency>
```

## 🧩 MicroProfile REST Client 4.0

The module also implements MicroProfile REST Client 4.0. `RestClientBuilder.newBuilder()` resolves to the Guiced builder
through the `RestClientBuilderResolver` service, and it needs no CDI.

```java
@Path("/greetings")
@RegisterRestClient(baseUri = "http://localhost:8080")
public interface GreetingClient {
    @GET
    @Path("/{name}")
    String greet(@PathParam("name") String name);
}

GreetingClient client = RestClientBuilder.newBuilder().baseUri(URI.create("http://localhost:8080"))
        .build(GreetingClient.class);
```

**Runtime requirements.** A Jakarta REST implementation that supplies a `RuntimeDelegate` must be on the module path;
`com.guicedee:rest` is the Guiced one, and it is a test dependency here, not a transitive one. MicroProfile Config
(`com.guicedee.services:config-core`), Jakarta JSON Processing, Jakarta JSON Binding and Reactive Streams are optional
and linked only when present. JSON-B is the default JSON binding when an implementation is present, as the
specification requires, and a registered `ContextResolver<Jsonb>` takes precedence; without JSON-B the Guiced default
Jackson mapper is used.

**Injection.** `MicroProfileRestClientModule` binds `@RestClient`-qualified injection of every interface annotated with
`@RegisterRestClient`, through Guice. `RestClientFactory` creates the client from the annotation and from MicroProfile
Config properties named `<interface name>/mp-rest/<name>`, then `<configKey>/mp-rest/<name>` (`url`, `uri`, `scope`,
`providers`, `connectTimeout`, `readTimeout`, `followRedirects`, `proxyAddress`, `queryParamStyle`,
`hostnameVerifier`, `keyStore*`, `trustStore*`, `disableDefaultMapper`). The default scope is dependent, as the
specification defines; a `scope` property or a scope annotation on the interface names another scope, which Guice resolves, so CDI scopes need the
CDI module. The programmatic builder never reads these properties.

**CDI is an add-on.** This module stays CDI free. With the Guiced CDI module on the module path, that module supplies
the same `@RestClient` clients as CDI beans (scope, creation, disposal and CDI interceptors included) and implements
`ClientInjectionProvider` to say so, which makes `MicroProfileRestClientModule` skip its own bindings so that each key
is bound once. Without it, Guice injection above applies unchanged.

**Performance.** Interface models, URI templates and provider selections are computed once and cached, and the shared
`java.net.http.HttpClient` is reused for clients with the same transport settings. For an injected `@RestClient`
(dependent scope builds a client per injection) the work that does not change between injections is done once per
interface, not once per client:

- The annotation and the MicroProfile Config properties of the interface are read once and kept (`RestClientSettings`),
  with the provider classes, the loaded key and trust stores and the hostname verifier. They stay valid while the
  MicroProfile Config of the context class loader is the same one, and are read again when it is replaced or after
  `RestClientFactory.reset()`, which the context's pre-destroy service calls. A property changed in place on a live
  configuration is therefore not seen by later injections until then.
- A client with a custom SSL context, trust or key store or hostname verifier shares its TLS context, and through it its
  JDK `HttpClient`, with every client built from the same material. The TLS contexts and the HTTP clients are kept in
  small bounded caches (32 entries each, least recently used first), so distinct material cannot accumulate JDK clients,
  each with a selector thread.
- The converter a `ParamConverterProvider` offers for a parameter and a value class, and the body reader or writer
  selected for a type and a media type, are remembered per client without building keys per call.
- Asynchronous calls run on virtual threads unless an executor is given.

`InjectionCostTest` measures what one injection costs (config lookups, key store loads, bytes, JDK client threads) and
writes the figures to `target/injection-cost.txt`.

**Scopes without CDI.** A `scope` property or scope annotation that is a CDI normal scope (`@ApplicationScoped`,
`@RequestScoped`, ...) needs the CDI module to bind it. Without the module, the start-up fails with a message that names
the interface, the scope and the CDI module, not Guice's "No scope is bound" error; `jakarta.inject.Singleton` and the
default dependent scope need nothing.

**Publication note.** The MicroProfile REST Client API 4.0 jar is an automatic module (`microprofile.rest.client.api`)
with no Guiced Services wrapper yet, so Maven warns when this module is published until one is provided.

## 🔌 SPI Extension Points

### `RestClientConfigurator`

Hook into `WebClientOptions` construction for custom SSL keystores, proxy settings, or other Vert.x options not covered by the annotation model:

```java
public class MyRestClientConfigurator implements RestClientConfigurator {

    @Override
    public WebClientOptions configure(String endpointName, Endpoint endpoint,
                                      WebClientOptions options) {
        if ("secure-api".equals(endpointName)) {
            options.setKeyCertOptions(myKeyCert);
            options.setProxyOptions(new ProxyOptions()
                .setHost("proxy.internal").setPort(3128));
        }
        return options;
    }
}
```

Register via JPMS:

```java
module my.app {
    requires com.guicedee.rest.client;

    provides com.guicedee.rest.client.RestClientConfigurator
        with my.app.MyRestClientConfigurator;
}
```

## 💉 Dependency Injection

`RestClient` instances are bound by `RestClientBinder` using the full parameterized type and `@Named` qualifier:

```java
public class OrderService {

    @Inject
    @Endpoint(url = "https://api.example.com/orders", method = "POST")
    @Named("create-order")
    private RestClient<OrderRequest, OrderResponse> orderClient;

    @Inject
    @Endpoint(url = "https://api.example.com/orders/{id}", method = "GET")
    @Named("get-order")
    private RestClient<Void, OrderResponse> getOrderClient;

    public Uni<OrderResponse> createOrder(OrderRequest request) {
        return orderClient.send(request);
    }

    public Uni<OrderResponse> getOrder(String id) {
        return getOrderClient.pathParam("id", id).send();
    }
}
```

### Injection point detection

`RestClientInjectionPointProvision` implements `InjectionPointProvider` to detect `@Endpoint`-annotated fields, ensuring Guice creates bindings for all discovered endpoints at startup.

## ❌ Error Handling

### `RestClientException`

All failures — HTTP errors, deserialization errors, and transport errors — are surfaced as `RestClientException`:

| Method | Returns `true` when |
|---|---|
| `isClientError()` | Status 400–499 |
| `isServerError()` | Status 500–599 |
| `isTransportError()` | No HTTP status (connection failure) |

| Getter | Purpose |
|---|---|
| `getStatusCode()` | HTTP status code (0 if transport error) |
| `getStatusMessage()` | HTTP status message or error description |
| `getResponseBody()` | Raw response body (if available) |

## 🔄 Startup Flow

```mermaid
flowchart TD
    n1["IGuiceContext.instance()"]
    n2["IGuicePreStartup hooks"]
    n1 --> n2
    n3["RestClientPreStartup<br/>sortOrder = MIN_VALUE + 100"]
    n2 --> n3
    n4["RestClientRegistry.scanAndRegisterEndpoints()"]
    n3 --> n4
    n5["ClassGraph scan for @Endpoint-annotated fields"]
    n4 --> n5
    n6["Extract @Named binding name, URL, Send/Receive types"]
    n4 --> n6
    n7["Wrap annotations with environment variable resolution"]
    n4 --> n7
    n8["Populate metadata maps<br/>definitions, URLs, types"]
    n4 --> n8
    n9["IGuiceModule hooks"]
    n1 --> n9
    n10["RestClientBinder"]
    n9 --> n10
    n11["scanAndRegisterEndpoints()<br/>idempotent guard"]
    n10 --> n11
    n12["For each endpoint:"]
    n10 --> n12
    n13["Build Key<RestClient<Send,Receive>> + @Named"]
    n10 --> n13
    n14["Build WebClientOptions from @EndpointOptions"]
    n10 --> n14
    n15["Apply RestClientConfigurator SPIs"]
    n10 --> n15
    n16["Cache WebClient per endpoint name"]
    n10 --> n16
    n17["bind(key).toProvider(RestClient::new)"]
    n10 --> n17
    n18["InjectionPointProvider detects @Endpoint fields"]
    n10 --> n18
```

## 🗺️ Module Graph

```mermaid
flowchart LR
    com_guicedee_rest_client["com.guicedee.rest.client"]
    com_guicedee_rest_client --> com_guicedee_client["com.guicedee.client<br/>Guiced SPI contracts, Environment"]
    com_guicedee_rest_client --> com_guicedee_vertx["com.guicedee.vertx<br/>Vert.x lifecycle, VertXPreStartup"]
    com_guicedee_rest_client --> com_guicedee_jsonrepresentation["com.guicedee.jsonrepresentation<br/>DefaultObjectMapper binding"]
    com_guicedee_rest_client --> io_vertx_web_client["io.vertx.web.client<br/>Vert.x WebClient"]
    com_guicedee_rest_client --> io_vertx_core["io.vertx.core<br/>Vert.x core, Future"]
    com_guicedee_rest_client --> com_fasterxml_jackson_databind["com.fasterxml.jackson.databind<br/>Jackson ObjectMapper"]
    com_guicedee_rest_client --> io_smallrye_mutiny["io.smallrye.mutiny<br/>Uni reactive type"]
    com_guicedee_rest_client --> com_google_guice["com.google.guice<br/>Guice injection"]
```

## 🧩 JPMS

Module name: **`com.guicedee.rest.client`**

The module:
- **exports** `com.guicedee.rest.client`, `com.guicedee.rest.client.annotations`, `com.guicedee.rest.client.implementations`
- **provides** `IGuiceModule` with `RestClientBinder`
- **provides** `IGuicePreStartup` with `RestClientPreStartup`
- **provides** `InjectionPointProvider` with `RestClientInjectionPointProvision`
- **uses** `RestClientConfigurator`

In non-JPMS environments, `META-INF/services` discovery still works.

## 🏗️ Key Classes

| Class | Package | Role |
|---|---|---|
| `RestClient` | `client` | Injectable REST client — `send()`, `publish()`, `pathParam()`, response deserialization |
| `RestClient.RequestBuilder` | `client` | Fluent builder for path params, headers, and query params |
| `RestClientException` | `client` | Unchecked exception with status code, message, body, and error category helpers |
| `RestClientConfigurator` | `client` | SPI for customizing `WebClientOptions` per endpoint |
| `Endpoint` | `annotations` | Annotation declaring URL, method, protocol, security, and options |
| `EndpointSecurity` | `annotations` | Nested annotation for authentication (Bearer, Basic, ApiKey) |
| `EndpointOptions` | `annotations` | Nested annotation for timeouts, SSL, pooling, retries |
| `RestClientRegistry` | `implementations` | Static registry — scans `@Endpoint` fields, stores metadata |
| `RestClientBinder` | `implementations` | Guice module — binds `RestClient` per `@Named` endpoint |
| `RestClientProvider` | `implementations` | Guice provider — constructs `RestClient` from registry metadata |
| `RestClientPreStartup` | `implementations` | Pre-startup hook — triggers classpath scanning |
| `RestClientInjectionPointProvision` | `implementations` | `InjectionPointProvider` — detects `@Endpoint` fields for binding |

## 🤝 Contributing

Issues and pull requests are welcome — please add tests for new authentication strategies, response types, or WebClient options.

## 📄 License

[Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0)
