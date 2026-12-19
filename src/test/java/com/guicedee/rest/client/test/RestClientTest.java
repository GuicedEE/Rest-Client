// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test;

import com.google.inject.name.Named;
import com.guicedee.client.IGuiceContext;
import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.RestClientException;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import com.guicedee.rest.client.implementations.RestClientProvider;
import com.guicedee.rest.client.implementations.RestClientRegistry;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class RestClientTest {

    @Endpoint(
            url = "http://localhost:" + TestHttpServer.PORT + "/test",
            method = "GET",
            options = @EndpointOptions(readTimeout = 5000))
    @Named("testGet")
    private RestClient<String, String> restClient;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/echo?source=endpoint", method = "POST",
            options = @EndpointOptions(defaultContentType = ""))
    @Named("testEcho")
    private RestClient<Object, String> echo;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/echo?source=endpoint", method = "POST",
            options = @EndpointOptions(defaultContentType = "application/custom"))
    @Named("testEchoWithContentType")
    private RestClient<byte[], String> echoWithContentType;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/missing")
    @Named("testMissing")
    private RestClient<Void, String> missing;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/auth",
            options = @EndpointOptions(connectTimeout = 5000, idleTimeout = 5000, defaultAccept = ""),
            security = @EndpointSecurity(token = "fixture-token", username = "test", password = "pass",
                    apiKey = "fixture-key", apiKeyHeader = "X-Fixture-Key"))
    @Named("testAuthCoverage")
    private RestClient<Void, String> auth;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/test")
    @Named("testBytesCoverage")
    private RestClient<Void, byte[]> bytes;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/json-object")
    @Named("testVertxObjectCoverage")
    private RestClient<Void, JsonObject> object;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/json-array")
    @Named("testVertxArrayCoverage")
    private RestClient<Void, JsonArray> array;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/test")
    @Named("testBufferCoverage")
    private RestClient<Void, Object> buffer;

    @Endpoint(url = "http://localhost:" + TestHttpServer.PORT + "/empty")
    @Named("testEmptyCoverage")
    private RestClient<Void, String> empty;

    @Endpoint(url = "http://[invalid")
    @Named("testInvalidUrlCoverage")
    private RestClient<Void, String> invalidUrl;

    @BeforeAll
    static void before() throws Exception {
        TestHttpServer.ensureStarted();
        IGuiceContext.registerModule("com.guicedee.rest.client.test");
        IGuiceContext.instance().inject();
    }

    @Test
    public void testRestHttpCall() {
        RestClientTest instance = IGuiceContext.get(RestClientTest.class);
        String result = instance.restClient
                .send()
                .onFailure()
                .invoke(err -> fail("REST call failed: " + err.getMessage()))
                .await()
                .atMost(java.time.Duration.ofSeconds(10));
        assertNotNull(result);
        assertEquals("hello from test server", result);
        System.out.println("Got: " + result);
    }

    @Test
    void preservesRequestBodyAndContentTypeAcrossDispatchPaths() {
        var client = IGuiceContext.get(RestClientTest.class);
        var timeout = Duration.ofSeconds(10);
        var headers = Map.of("Content-Type", "text/plain");
        var query = Map.of("source", "caller");

        assertEquals("text/plain|endpoint,caller|", client.echo.send(null, headers, query).await().atMost(timeout));
        assertEquals("application/json|endpoint,caller|{\"value\":7}",
                client.echo.send(Map.of("value", 7), headers, query).await().atMost(timeout));

        byte[] bytes = {0, 65, 127};
        assertEquals("application/octet-stream|endpoint,caller|\0A\u007f",
                client.echo.send(bytes, headers, query).await().atMost(timeout));
        assertEquals("application/custom|endpoint,caller|\0A\u007f",
                client.echoWithContentType.send(bytes, headers, query).await().atMost(timeout));
    }

    @Test
    void preservesHttpFailureDetails() {
        var client = IGuiceContext.get(RestClientTest.class);
        var failure = assertThrows(RestClientException.class,
                () -> client.missing.send().await().atMost(Duration.ofSeconds(10)));
        assertEquals(404, failure.getStatusCode());
        assertEquals("Not Found: /missing", failure.getResponseBody());
    }

    @Test
    void appliesConfiguredAuthenticationHeaders() {
        var client = IGuiceContext.get(RestClientTest.class).auth;
        String authType = "REST_CLIENT_AUTH_TYPE_testAuthCoverage";
        String token = "REST_CLIENT_TOKEN_testAuthCoverage";
        String previousType = System.getProperty(authType);
        String previousToken = System.getProperty(token);
        var timeout = Duration.ofSeconds(5);
        try {
            System.setProperty(authType, "Bearer");
            assertEquals("Bearer fixture-token|null", client.send().await().atMost(timeout));
            System.setProperty(authType, "JWT");
            assertEquals("Bearer fixture-token|null", client.send().await().atMost(timeout));
            System.setProperty(token, "");
            assertEquals("null|null", client.send().await().atMost(timeout));
            System.setProperty(authType, "Basic");
            assertEquals("Basic dGVzdDpwYXNz|null", client.send().await().atMost(timeout));
            System.setProperty(authType, "ApiKey");
            assertEquals("null|fixture-key", client.send().await().atMost(timeout));
            System.setProperty(authType, "OAuth2");
            assertEquals("null|null", client.send().await().atMost(timeout));
            System.setProperty(authType, "MutualTLS");
            assertEquals("null|null", client.send().await().atMost(timeout));
        } finally {
            restoreProperty(authType, previousType);
            restoreProperty(token, previousToken);
        }
    }

    @Test
    void decodesVertxSpecificResponseTypesAndReportsInvalidRequestUrl() {
        var client = IGuiceContext.get(RestClientTest.class);
        var timeout = Duration.ofSeconds(5);
        assertArrayEquals("hello from test server".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                client.bytes.send().await().atMost(timeout));
        assertEquals(7, client.object.send().await().atMost(timeout).getInteger("revision"));
        assertTrue(client.array.send().await().atMost(timeout).getJsonObject(0).getBoolean("active"));
        assertEquals("hello from test server",
                assertInstanceOf(Buffer.class, client.buffer.send().await().atMost(timeout)).toString());
        assertNull(client.empty.send().await().atMost(timeout));
        var failed = assertThrows(RestClientException.class, () -> client.invalidUrl.send().await().atMost(timeout));
        assertTrue(failed.getMessage().contains("Error preparing REST request"));
        assertInstanceOf(IllegalArgumentException.class, failed.getCause());
    }

    @Test
    void registersUnnamedRelativeEndpointAndPreservesGenericMetadata() throws Exception {
        String binding = "/registry-coverage";
        var type = UnnamedEndpoint.class.getDeclaredField("relativeWithoutPackageBase").getGenericType();
        assertEquals(binding, RestClientRegistry.getEndpointBaseUrls().get(binding));
        assertEquals(type, RestClientRegistry.getEndpointFieldTypes().get(binding));
        assertEquals(String.class, RestClientRegistry.getEndpointSendTypes().get(binding));
        assertEquals("java.util.List<java.lang.String>",
                RestClientRegistry.getEndpointReceiveTypes().get(binding).getTypeName());
        assertEquals(List.class, RestClientRegistry.getEndpointReceiveClasses().get(binding));
        assertEquals("POST", RestClientRegistry.getEndpointDefinitions().get(binding).method());
    }

    @Test
    void buildsProviderClientFromRegisteredEndpointAndRejectsUnknownBinding() {
        var provided = new RestClientProvider("testGet").get();
        assertEquals("hello from test server", provided.send().await().atMost(Duration.ofSeconds(5)));
        var missing = assertThrows(IllegalStateException.class,
                () -> new RestClientProvider("missingCoverageBinding").get());
        assertTrue(missing.getMessage().contains("missingCoverageBinding"));
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static class UnnamedEndpoint {
        @Endpoint(url = "/registry-coverage", method = "POST")
        private RestClient<String, List<String>> relativeWithoutPackageBase;
    }
}
