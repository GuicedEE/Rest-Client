package com.guicedee.rest.client.test;

import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.RestClientTransport;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RestClientTransportTest {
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

    private static RestClientTransport.Request request(byte[] body) {
        return new RestClientTransport.Request("POST", "example.test", 80, false, "/", List.of(), Map.of(), body, 1000);
    }
}
