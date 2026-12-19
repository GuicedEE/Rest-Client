// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test;

import com.google.inject.name.Named;
import com.guicedee.client.IGuiceContext;
import com.guicedee.rest.client.RestClient;
import com.guicedee.rest.client.annotations.Endpoint;
import com.guicedee.rest.client.annotations.EndpointOptions;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import com.guicedee.rest.client.implementations.RestClientRegistry;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for GuicedEE/GuicedVertxWeb#4 (REST client): configuration A, call, destroy, configuration
 * B, call, in one JVM against loopback fixtures that the test owns. A and B differ in endpoint URL and OAuth2 token
 * endpoint. A's cached token, A's base URL, A's WebClient and A's pending request must not reach into B.
 */
public class RestClientResetTest {
    private static final String HOST = "127.0.0.1";
    private static final String[] KEYS = {
        "REST_CLIENT_URL_resetWho", "REST_CLIENT_URL_resetHang", "REST_CLIENT_OAUTH2_TOKEN_URL_resetWho"
    };

    /** A resource-owning holder: the framework injects the clients. */
    public static class Clients {
        @Endpoint(
                url = "http://127.0.0.1:1/who",
                method = "GET",
                security =
                        @EndpointSecurity(
                                value = EndpointSecurity.SecurityType.OAuth2,
                                oauth2TokenUrl = "http://127.0.0.1:1/token",
                                oauth2ClientId = "reset app",
                                oauth2ClientSecret = "local&fixture"),
                options = @EndpointOptions(readTimeout = 5000))
        @Named("resetWho")
        public RestClient<String, String> who;

        @Endpoint(url = "http://127.0.0.1:1/hang", method = "GET", options = @EndpointOptions(readTimeout = 60000))
        @Named("resetHang")
        public RestClient<String, String> hang;
    }

    /** One generation's remote: answers /who with its name and the bearer it saw, issues tokens, hangs /hang. */
    private static final class Remote implements AutoCloseable {
        final Vertx vertx = Vertx.vertx();
        final HttpServer server;
        final String name;
        final AtomicInteger tokens = new AtomicInteger();
        final AtomicInteger hangs = new AtomicInteger();
        final CompletableFuture<String> tokenForm = new CompletableFuture<>();

        Remote(String name) throws Exception {
            this.name = name;
            server = vertx.createHttpServer()
                    .requestHandler(request -> {
                        switch (request.path()) {
                            case "/token" -> request.body().onSuccess(body -> {
                                tokenForm.complete(body.toString());
                                tokens.incrementAndGet();
                                request.response()
                                        .putHeader("Content-Type", "application/json")
                                        .end("{\"access_token\":\"token-" + name + "\",\"expires_in\":3600}");
                            });
                            case "/who" ->
                                request.response()
                                        .putHeader("Content-Type", "text/plain")
                                        .end(name + ":" + request.getHeader("Authorization"));
                            case "/hang" -> hangs.incrementAndGet(); // never answered
                            default -> request.response().setStatusCode(404).end();
                        }
                    })
                    .listen(0, HOST)
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS);
        }

        int port() {
            return server.actualPort();
        }

        String url(String path) {
            return "http://" + HOST + ":" + port() + path;
        }

        @Override
        public void close() throws Exception {
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    private final Map<String, String> previous = new HashMap<>();

    @AfterEach
    void restore() {
        try {
            IGuiceContext.instance().destroy();
        } finally {
            for (String key : KEYS) {
                String value = previous.remove(key);
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            }
        }
    }

    private void set(String key, String value) {
        previous.putIfAbsent(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static Clients start() throws Exception {
        IGuiceContext.instance().destroy(); // other test classes may have left a context with default endpoint URLs
        IGuiceContext.registerModule("com.guicedee.rest.client.test");
        IGuiceContext.instance().inject();
        return IGuiceContext.get(Clients.class);
    }

    private static String call(RestClient<String, String> client) {
        return client.send().await().atMost(java.time.Duration.ofSeconds(10));
    }

    @Test
    void endpointsTokensAndPendingCallsDoNotSurviveDestroy() throws Exception {
        try (var a = new Remote("A");
                var b = new Remote("B")) {
            // ---- A
            set("REST_CLIENT_URL_resetWho", a.url("/who"));
            set("REST_CLIENT_URL_resetHang", a.url("/hang"));
            set("REST_CLIENT_OAUTH2_TOKEN_URL_resetWho", a.url("/token"));
            var clientsA = start();
            assertEquals("A:Bearer token-A", call(clientsA.who));
            assertEquals("grant_type=client_credentials&client_id=reset+app&client_secret=local%26fixture",
                    a.tokenForm.get(10, TimeUnit.SECONDS));
            assertEquals("A:Bearer token-A", call(clientsA.who));
            assertEquals(1, a.tokens.get());
            assertTrue(RestClientRegistry.getEndpointDefinitions().containsKey("resetWho"));

            // A call that A's remote never answers must be released when A is destroyed, not left pending.
            CompletableFuture<String> pending = clientsA.hang.send().subscribeAsCompletionStage();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (a.hangs.get() == 0 && System.nanoTime() < deadline) Thread.sleep(20);
            assertEquals(1, a.hangs.get(), "the pending request reached A's remote");
            assertFalse(pending.isDone());

            IGuiceContext.instance().destroy();
            var failure = assertThrows(
                    ExecutionException.class,
                    () -> pending.get(10, TimeUnit.SECONDS),
                    "A's pending call must fail when A is destroyed");
            assertFalse(failure.getCause() instanceof TimeoutException);
            assertTrue(
                    RestClientRegistry.getEndpointDefinitions().isEmpty(),
                    "A's endpoint registry survived destroy: " + RestClientRegistry.getEndpointDefinitions());

            // ---- B: its own remote, its own token endpoint
            set("REST_CLIENT_URL_resetWho", b.url("/who"));
            set("REST_CLIENT_URL_resetHang", b.url("/hang"));
            set("REST_CLIENT_OAUTH2_TOKEN_URL_resetWho", b.url("/token"));
            int hitsOnA = a.tokens.get();
            var clientsB = start();
            assertEquals("B:Bearer token-B", call(clientsB.who), "A's base URL, WebClient or token served B");
            assertEquals(1, b.tokens.get(), "B fetched its own token");
            assertEquals(hitsOnA, a.tokens.get(), "B never talked to A's token endpoint");
        }
    }

    @Test
    void closedRemoteIsAConnectionFailureNotAStaleSuccess() throws Exception {
        int port;
        try (var a = new Remote("A")) {
            port = a.port();
            set("REST_CLIENT_URL_resetWho", a.url("/who"));
            set("REST_CLIENT_URL_resetHang", a.url("/hang"));
            set("REST_CLIENT_OAUTH2_TOKEN_URL_resetWho", a.url("/token"));
            assertEquals("A:Bearer token-A", call(start().who));
            IGuiceContext.instance().destroy();
        }
        try (var closed = new Socket()) {
            assertThrows(ConnectException.class, () -> closed.connect(new InetSocketAddress(HOST, port), 2000));
        }
        // B points at the closed A: it must fail on the connection, not replay A's cached token or response.
        var clients = start();
        assertThrows(RuntimeException.class, () -> call(clients.who));
    }
}
