package com.guicedee.rest.client.test;

import com.google.inject.name.Named;
import com.guicedee.client.IGuiceContext;
import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.RestClientException;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import org.junit.jupiter.api.*;

import java.time.Duration;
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
}
