// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test;

import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.RestClientException;
import com.guicedee.rest.client.RestClientTransport;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RestClientTransportTest {
    private static final Duration WAIT = Duration.ofSeconds(5);

    @Test
    void requestUsesBodyContentsForEquality() {
        var first = request(new byte[] {1, 2});
        var second = request(new byte[] {1, 2});
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, request(new byte[] {1, 3}));
        assertNotEquals(request(null), request(new byte[0]));
        assertTrue(first.toString().contains("body=2 bytes"));
    }

    @Test
    void responseUsesBodyContentsAndLocationForEquality() {
        var first = new RestClientTransport.Response(200, "OK", new byte[] {1, 2});
        var second = new RestClientTransport.Response(200, "OK", new byte[] {1, 2});
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new RestClientTransport.Response(200, "OK", new byte[] {1, 3}));
        assertNotEquals(first, new RestClientTransport.Response(200, "OK", new byte[] {1, 2}, "/other"));
        assertTrue(first.toString().contains("body=2 bytes"));
    }

    @Test
    void portableClientUsesSchemePortsAndDecodesRedirectResponse() {
        List<RestClientTransport.Request> requests = new ArrayList<>();
        RestClientTransport transport = request -> {
            requests.add(request);
            var response = requests.size() == 1
                    ? new RestClientTransport.Response(303, "See Other", null, "https://example.test/next")
                    : new RestClientTransport.Response(200, "OK", "done".getBytes(StandardCharsets.UTF_8));
            return Uni.createFrom().item(response);
        };
        var client = RestClient.<Void, String>usingTransport(transport, new ObjectMapper(), "portable",
                "http://example.test/start", "GET", Void.class, String.class, String.class,
                new RestClientTransport.Options(1000, "text/plain", ""));

        assertEquals("done", client.send().await().atMost(Duration.ofSeconds(10)));
        assertEquals(2, requests.size());
        assertEquals(80, requests.getFirst().port());
        assertFalse(requests.getFirst().tls());
        assertEquals(443, requests.getLast().port());
        assertTrue(requests.getLast().tls());
        assertEquals("/next", requests.getLast().requestTarget());
    }

    @Test
    void fluentRequestsEncodePathAndPreserveRepeatedQueryAndHeaders() {
        List<RestClientTransport.Request> requests = new ArrayList<>();
        var client = client(request -> {
            requests.add(request);
            return Uni.createFrom().item(new RestClientTransport.Response(200, "OK", bytes("done")));
        }, "https://example.test:8443/items/{id}/{part}?tag=original", String.class);
        assertEquals(HttpMethod.POST, client.getDefaultMethod());

        var request = client.pathParam("id", "a /+").pathParam("part", "é")
                .headers(Map.of("X-Test", "present", "Accept", "text/plain"))
                .queryParams(Map.of("tag", "extra"));
        var response = request.send(Map.of("value", 7));
        assertTrue(requests.isEmpty());
        assertEquals("done", response.await().atMost(WAIT));
        assertEquals("done", request.send().await().atMost(WAIT));
        assertNull(request.publish(bytes("raw")).await().atMost(WAIT));
        assertEquals(3, requests.size());
        var sent = requests.getFirst();
        assertEquals("/items/a%20%2F%2B/%C3%A9", sent.path());
        assertEquals(8443, sent.port());
        assertTrue(sent.tls());
        assertEquals(List.of(new RestClientTransport.Parameter("tag", "original"),
                new RestClientTransport.Parameter("tag", "extra")), sent.query());
        assertEquals(Map.of("Content-Type", "application/json", "Accept", "text/plain", "X-Test", "present"),
                sent.headers());
        assertArrayEquals(bytes("{\"value\":7}"), sent.body());
        assertNull(requests.get(1).body());
        assertEquals("application/octet-stream", requests.getLast().headers().get("Content-Type"));
        assertArrayEquals(bytes("raw"), requests.getLast().body());
    }

    @Test
    void rejectsMissingPathParameterBeforeDispatch() {
        var client = client(request -> fail("An unresolved URL must never reach the transport"),
                "http://example.test/{first}/{second}", String.class);
        var failure = assertThrows(IllegalArgumentException.class,
                () -> client.pathParam("first", "one").send().await().atMost(WAIT));
        assertTrue(failure.getMessage().contains("{second}"));
    }

    @Test
    void distinguishesPreparationTransportAndHttpFailures() {
        AtomicInteger calls = new AtomicInteger();
        var invalid = client(request -> {
            calls.incrementAndGet();
            return Uni.createFrom().nullItem();
        }, "http://", String.class);
        var preparation = assertThrows(RestClientException.class, () -> invalid.send().await().atMost(WAIT));
        assertTrue(preparation.getMessage().contains("Error preparing REST request"));
        assertInstanceOf(IllegalArgumentException.class, preparation.getCause());
        assertEquals(0, calls.get());

        var cause = new IllegalStateException("fixture transport failure");
        var broken = client(request -> Uni.createFrom().failure(cause), "http://example.test/", String.class);
        var transport = assertThrows(RestClientException.class, () -> broken.send().await().atMost(WAIT));
        assertSame(cause, transport.getCause());
        assertTrue(transport.getMessage().contains("REST POST http://example.test/ failed"));

        var denied = client(request -> Uni.createFrom().item(
                new RestClientTransport.Response(403, "Forbidden", bytes("fixture rejection"))),
                "http://example.test/", String.class);
        var http = assertThrows(RestClientException.class, () -> denied.send().await().atMost(WAIT));
        assertEquals(403, http.getStatusCode());
        assertEquals("fixture rejection", http.getResponseBody());
    }

    @Test
    void handlesEmptyAndVoidResponsesAndRejectsNonportableTypes() {
        var url = "http://example.test/";
        RestClientTransport empty = request -> Uni.createFrom().item(
                new RestClientTransport.Response(200, "OK", new byte[0]));
        RestClientTransport absent = request -> Uni.createFrom().item(
                new RestClientTransport.Response(204, "No Content", null));
        RestClientTransport present = request -> Uni.createFrom().item(
                new RestClientTransport.Response(200, "OK", bytes("ignored")));
        assertNull(client(empty, url, String.class).send().await().atMost(WAIT));
        assertNull(client(absent, url, String.class).send().await().atMost(WAIT));
        assertNull(client(present, url, Void.class).send().await().atMost(WAIT));
        for (var type : List.of(Object.class, io.vertx.core.buffer.Buffer.class, JsonObject.class, JsonArray.class)) {
            var failure = assertThrows(IllegalArgumentException.class, () -> client(empty, url, type));
            assertTrue(failure.getMessage().endsWith(type.getName()));
        }
    }

    @Test
    void resolvesRelativeTargetAndDecodesPortablePayloads() {
        List<RestClientTransport.Request> requests = new ArrayList<>();
        var raw = client(request -> {
            requests.add(request);
            return Uni.createFrom().item(new RestClientTransport.Response(200, "OK", bytes("binary fixture")));
        }, "relative/path?tag=one&ignored", byte[].class);
        assertArrayEquals(bytes("binary fixture"), raw.send(null, Map.of(), Map.of(), Map.of()).await().atMost(WAIT));
        var sent = requests.getFirst();
        assertEquals("localhost", sent.host());
        assertEquals("/relative/path?tag=one", sent.requestTarget());
        assertEquals(80, sent.port());

        var json = client(request -> Uni.createFrom().item(
                new RestClientTransport.Response(200, "OK", bytes("{\"value\":7}"))), "/relative", Map.class);
        assertEquals(Map.of("value", 7), json.send().await().atMost(WAIT));
        assertNull(json.publish(Map.of("value", 8)).await().atMost(WAIT));

        var malformed = client(request -> Uni.createFrom().item(
                new RestClientTransport.Response(200, "OK", bytes("{"))), "/relative", Map.class);
        var error = assertThrows(RestClientException.class, () -> malformed.send().await().atMost(WAIT));
        assertEquals(200, error.getStatusCode());
        assertEquals("{", error.getResponseBody());
        assertTrue(error.getMessage().contains("Deserialization failed for Map"));
    }

    @Test
    void resolvesSameOriginQueryRedirectAndDropsCrossOriginCredentials() {
        List<RestClientTransport.Request> requests = new ArrayList<>();
        var client = redirectClient(request -> {
            requests.add(request);
            var response = switch (requests.size()) {
                case 1 -> new RestClientTransport.Response(302, "Found", null, "?new=next");
                case 2 -> new RestClientTransport.Response(307, "Redirect", null, "https://other.test");
                default -> new RestClientTransport.Response(200, "OK", bytes("finished"));
            };
            return Uni.createFrom().item(response);
        }, "GET", new RestClientTransport.Options(1000, "", ""));
        var headers = Map.of("Authorization", "Bearer fixture", "Proxy-Authorization", "fixture-proxy",
                "Cookie", "fixture=1", "Host", "override.test", "X-Trace", "keep");

        assertEquals("finished", client.send(null, headers, null).await().atMost(WAIT));
        assertEquals(3, requests.size());
        var sameOrigin = requests.get(1);
        assertEquals("/items/current?new=next", sameOrigin.requestTarget());
        assertEquals(Map.of("Authorization", "Bearer fixture", "Proxy-Authorization", "fixture-proxy",
                "X-Trace", "keep"), sameOrigin.headers());
        var crossOrigin = requests.getLast();
        assertEquals("other.test", crossOrigin.host());
        assertEquals("/", crossOrigin.requestTarget());
        assertEquals(Map.of("X-Trace", "keep"), crossOrigin.headers());
    }

    @Test
    void stopsAtRedirectLimitOrWhenFollowingIsDisabled() {
        AtomicInteger requests = new AtomicInteger();
        RestClientTransport transport = request -> {
            requests.incrementAndGet();
            return Uni.createFrom().item(new RestClientTransport.Response(308, "Redirect", null, "/next"));
        };
        var disabled = redirectClient(transport, "GET", new RestClientTransport.Options(1000, "", "", false, false, 0));
        var limited = redirectClient(transport, "GET", new RestClientTransport.Options(1000, "", "", false, true, 1));
        var first = assertThrows(RestClientException.class, () -> disabled.send().await().atMost(WAIT));
        assertEquals(308, first.getStatusCode());
        assertEquals(1, requests.get());
        var second = assertThrows(RestClientException.class, () -> limited.send().await().atMost(WAIT));
        assertEquals(308, second.getStatusCode());
        assertEquals(3, requests.get());
    }

    @Test
    void rejectsInvalidRedirectAuthorityAndDoesNotFollowUnsupportedRedirects() {
        var options = new RestClientTransport.Options(1000, "", "");
        for (var location : List.of("http://user@example.test/", "http://example.test:65536/", "http:/missing-host")) {
            var client = redirectClient(request -> Uni.createFrom().item(
                    new RestClientTransport.Response(301, "Moved", null, location)), "GET", options);
            var failure = assertThrows(RestClientException.class, () -> client.send().await().atMost(WAIT));
            assertEquals("Invalid HTTP redirect authority", failure.getCause().getMessage());
        }
        assertRedirectNotFollowed(302, "GET", "ftp://example.test/");
        assertRedirectNotFollowed(307, "POST", "/next");
        assertRedirectNotFollowed(300, "GET", "/next");
    }

    private static void assertRedirectNotFollowed(int status, String method, String location) {
        AtomicInteger requests = new AtomicInteger();
        var client = redirectClient(request -> {
            requests.incrementAndGet();
            return Uni.createFrom().item(new RestClientTransport.Response(status, "Redirect", null, location));
        }, method, new RestClientTransport.Options(1000, "", ""));
        var failure = assertThrows(RestClientException.class, () -> client.send().await().atMost(WAIT));
        assertEquals(status, failure.getStatusCode());
        assertEquals(1, requests.get());
    }

    private static RestClient<Object, String> redirectClient(RestClientTransport transport, String method,
            RestClientTransport.Options options) {
        return RestClient.usingTransport(transport, new ObjectMapper(), "redirectCoverage",
                "http://example.test/items/current?old=first", method,
                Object.class, String.class, String.class, options);
    }

    private static <R> RestClient<Object, R> client(RestClientTransport transport, String url, Class<R> receiveClass) {
        return RestClient.usingTransport(transport, new ObjectMapper(), "transportCoverage", url, "POST",
                Object.class, receiveClass, receiveClass, new RestClientTransport.Options(1000, "application/json", ""));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static RestClientTransport.Request request(byte[] body) {
        return new RestClientTransport.Request("POST", "example.test", 80, false, "/", List.of(), Map.of(), body, 1000);
    }
}
