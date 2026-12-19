// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test;

import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import com.guicedee.rest.client.implementations.RestClientRegistry;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static com.guicedee.rest.client.annotations.Endpoint.Protocol.HTTP;
import static com.guicedee.rest.client.annotations.Endpoint.Protocol.HTTP2;
import static com.guicedee.rest.client.annotations.EndpointSecurity.SecurityType.Basic;
import static com.guicedee.rest.client.annotations.EndpointSecurity.SecurityType.MutualTLS;
import static org.junit.jupiter.api.Assertions.*;

class RestClientRegistryTest {
    private static final String BINDING = "registryCoverage";
    private static final Endpoint SOURCE = Configured.class.getAnnotation(Endpoint.class);

    @Test
    void resolvesEndpointAndSecurityOverridesAndRetainsResolvedViews() {
        withOverrides(Map.ofEntries(
                Map.entry("URL", "https://override.test"),
                Map.entry("METHOD", "PATCH"),
                Map.entry("PROTOCOL", "HTTP2"),
                Map.entry("AUTH_TYPE", "Basic"),
                Map.entry("TOKEN", "fixture-token"),
                Map.entry("USERNAME", "fixture-user"),
                Map.entry("PASSWORD", "fixture-password"),
                Map.entry("API_KEY", "fixture-key"),
                Map.entry("API_KEY_HEADER", "X-Fixture-Key"),
                Map.entry("CLIENT_CERT_PATH", "fixture.p12"),
                Map.entry("CLIENT_CERT_PASSWORD", "fixture-store-password"),
                Map.entry("CLIENT_CERT_TYPE", "PKCS12")), () -> {
            var endpoint = RestClientRegistry.wrapEndpoint(SOURCE, BINDING);
            assertEquals(Endpoint.class, endpoint.annotationType());
            assertEquals("https://override.test", endpoint.url());
            assertEquals("PATCH", endpoint.method());
            assertEquals(HTTP2, endpoint.protocol());
            assertSame(endpoint, RestClientRegistry.wrapEndpoint(endpoint, "otherEndpoint"));

            var security = endpoint.security();
            assertEquals(EndpointSecurity.class, security.annotationType());
            assertEquals(Basic, security.value());
            assertEquals("fixture-token", security.token());
            assertEquals("fixture-user", security.username());
            assertEquals("fixture-password", security.password());
            assertEquals("fixture-key", security.apiKey());
            assertEquals("X-Fixture-Key", security.apiKeyHeader());
            assertEquals("fixture.p12", security.clientCertPath());
            assertEquals("fixture-store-password", security.clientCertPassword());
            assertEquals("PKCS12", security.clientCertType());
            assertSame(security, RestClientRegistry.wrapSecurity(security, "otherEndpoint"));
            assertNull(RestClientRegistry.wrapSecurity(null, BINDING));
        });
    }

    @Test
    void retainsAnnotationDefaultsForInvalidEnumOverridesAndRejectsInvalidTimeout() {
        withOverrides(Map.of("PROTOCOL", "unknown", "AUTH_TYPE", "unknown", "READ_TIMEOUT", "invalid"), () -> {
            var endpoint = RestClientRegistry.wrapEndpoint(SOURCE, BINDING);
            assertEquals(HTTP, endpoint.protocol());
            assertEquals(MutualTLS, endpoint.security().value());
            assertThrows(NumberFormatException.class, endpoint.options()::readTimeout);
        });
    }

    @Test
    void resolvesConnectionOptionsAndAnnotationPlaceholders() {
        withOverrides(Map.of("READ_TIMEOUT", "250", "RETRY_ATTEMPTS", "2", "RETRY_DELAY", "125",
                "MAX_WS_FRAME_SIZE", "16384", "MAX_WAIT_QUEUE_SIZE", "5", "PIPELINING", "true"), () -> {
            var options = RestClientRegistry.wrapEndpoint(SOURCE, BINDING).options();
            assertEquals(EndpointOptions.class, options.annotationType());
            assertEquals(250, options.readTimeout());
            assertEquals(2, options.retryAttempts());
            assertEquals(125L, options.retryDelay());
            assertEquals(16384, options.maxWebSocketFrameSize());
            assertEquals(5, options.maxWaitQueueSize());
            assertTrue(options.pipelining());
            assertEquals("prefix-250", RestClient.resolveEnvPlaceholder("prefix-${REST_CLIENT_READ_TIMEOUT_registryCoverage}"));
            assertEquals("", RestClient.resolveEnvPlaceholder(""));
            assertNull(RestClient.resolveEnvPlaceholder(null));
        });
    }

    private static void withOverrides(Map<String, String> overrides, Runnable assertions) {
        Map<String, String> previous = new HashMap<>();
        try {
            overrides.forEach((setting, value) -> {
                String key = "REST_CLIENT_" + setting + "_" + BINDING;
                previous.put(key, System.setProperty(key, value));
            });
            assertions.run();
        } finally {
            previous.forEach((key, value) -> {
                if (value == null) {
                    System.clearProperty(key);
                } else {
                    System.setProperty(key, value);
                }
            });
        }
    }

    @Endpoint(url = "https://default.test", security = @EndpointSecurity(MutualTLS))
    private static class Configured {}
}
