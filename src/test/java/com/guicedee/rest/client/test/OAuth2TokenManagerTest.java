// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test;

import com.guicedee.rest.client.OAuth2TokenManager;
import com.guicedee.rest.client.annotations.EndpointSecurity;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class OAuth2TokenManagerTest {
    private static final String ENDPOINT = "oauthCoverage";
    private static final String URL_PROPERTY = "REST_CLIENT_OAUTH2_TOKEN_URL_" + ENDPOINT;

    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<TokenReply> reply = new AtomicReference<>(
            new TokenReply(200, "{\"access_token\":\"first\"}"));
    private final AtomicReference<TokenRequest> lastRequest = new AtomicReference<>();
    private Vertx vertx;
    private String previousUrl;

    @BeforeEach
    void startTokenServer() throws Exception {
        previousUrl = System.getProperty(URL_PROPERTY);
        OAuth2TokenManager.clearCache();
        vertx = Vertx.vertx();
        var server = vertx.createHttpServer().requestHandler(request -> request.body().onSuccess(body -> {
            lastRequest.set(new TokenRequest(request.method(), request.getHeader("Content-Type"),
                    request.getHeader("Accept"), body.toString()));
            requests.incrementAndGet();
            TokenReply response = reply.get();
            request.response().setStatusCode(response.status()).end(response.body());
        })).listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        System.setProperty(URL_PROPERTY, "http://127.0.0.1:" + server.actualPort() + "/token");
    }

    @AfterEach
    void closeTokenServer() throws Exception {
        if (previousUrl == null) {
            System.clearProperty(URL_PROPERTY);
        } else {
            System.setProperty(URL_PROPERTY, previousUrl);
        }
        OAuth2TokenManager.clearCache();
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void encodesCredentialsAndReusesTokenUntilCleared() {
        var security = Credentials.class.getAnnotation(EndpointSecurity.class);
        assertEquals("first", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals(new TokenRequest(HttpMethod.POST, "application/x-www-form-urlencoded", "application/json",
                "grant_type=client_credentials&client_id=client+%2B&client_secret=fixture+%26&scope=read+write"),
                lastRequest.get());

        reply.set(new TokenReply(201, "{\"access_token\":\"second\",\"expires_in\":3600}"));
        assertEquals("first", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals(1, requests.get());
        OAuth2TokenManager.clearToken(ENDPOINT);
        assertEquals("second", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals(2, requests.get());
    }

    @Test
    void refreshesFromInsideExpiryBufferWithoutWaiting() {
        var security = Defaults.class.getAnnotation(EndpointSecurity.class);
        reply.set(new TokenReply(200, "{\"access_token\":\"short-lived\",\"expires_in\":1}"));
        assertEquals("short-lived", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals("grant_type=client_credentials", lastRequest.get().body());

        reply.set(new TokenReply(200, "{\"access_token\":\"refreshed\"}"));
        assertEquals("refreshed", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals(2, requests.get());
    }

    @Test
    void rejectsUnusableResponsesAndRetriesOnTheNextCall() {
        var security = Defaults.class.getAnnotation(EndpointSecurity.class);
        reply.set(new TokenReply(401, "{\"access_token\":\"must-not-cache\"}"));
        assertNull(OAuth2TokenManager.getToken(ENDPOINT, security));
        reply.set(new TokenReply(200, "{}"));
        assertNull(OAuth2TokenManager.getToken(ENDPOINT, security));
        reply.set(new TokenReply(200, "{\"access_token\":\"\"}"));
        assertNull(OAuth2TokenManager.getToken(ENDPOINT, security));
        reply.set(new TokenReply(200, "{"));
        assertNull(OAuth2TokenManager.getToken(ENDPOINT, security));
        reply.set(new TokenReply(200, "{\"access_token\":\"recovered\"}"));
        assertEquals("recovered", OAuth2TokenManager.getToken(ENDPOINT, security));
        assertEquals(5, requests.get());
    }

    @Test
    void returnsNoTokenWhenUrlIsAbsent() {
        assertNull(OAuth2TokenManager.getToken("oauthCoverageUnconfigured",
                Defaults.class.getAnnotation(EndpointSecurity.class)));
        assertEquals(0, requests.get());
    }

    @EndpointSecurity(oauth2ClientId = "client +", oauth2ClientSecret = "fixture &", oauth2Scopes = "read write")
    private static class Credentials {}

    @EndpointSecurity
    private static class Defaults {}

    private record TokenRequest(HttpMethod method, String contentType, String accept, String body) {}

    private record TokenReply(int status, String body) {}
}
