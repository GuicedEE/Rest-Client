// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.guicedee.rest.client.microprofile.RestClientFactory;
import com.sun.net.httpserver.HttpServer;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The configuration and scope rules of the client that a container injects as {@code @RestClient}. */
class RestClientFactoryTest {
    private static HttpServer server;

    @RegisterRestClient(configKey = "factory-key")
    @Path("/hello")
    public interface Keyed {
        @GET
        String hello();
    }

    /** Not registered, so Guice never binds it: the scope rules read the annotation only. */
    @Singleton
    public interface Shared {
        @GET
        String hello();
    }

    @RegisterRestClient
    public interface Plain {
        @GET
        String hello();
    }

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ("hello from " + exchange.getRequestURI().getPath()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        System.clearProperty("factory-key/mp-rest/url");
        System.clearProperty(Plain.class.getName() + "/mp-rest/uri");
        System.clearProperty(Plain.class.getName() + "/mp-rest/scope");
    }

    private static String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void configKeyUrlIsApplied() {
        System.setProperty("factory-key/mp-rest/url", address());
        assertEquals("hello from /hello", RestClientFactory.create(Keyed.class).hello());
    }

    @Test
    void interfaceNameUriIsApplied() {
        System.setProperty(Plain.class.getName() + "/mp-rest/uri", address() + "/plain");
        assertEquals("hello from /plain", RestClientFactory.create(Plain.class).hello());
    }

    @Test
    void scopeIsDependentUnlessNamed() {
        assertNull(RestClientFactory.scope(Plain.class));
        assertSame(Singleton.class, RestClientFactory.scope(Shared.class));
        System.setProperty(Plain.class.getName() + "/mp-rest/scope", Singleton.class.getName());
        assertSame(Singleton.class, RestClientFactory.scope(Plain.class));
        System.clearProperty(Plain.class.getName() + "/mp-rest/scope");
    }
}
