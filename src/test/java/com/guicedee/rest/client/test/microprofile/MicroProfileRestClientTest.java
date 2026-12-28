// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.ext.QueryParamStyle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the CDI-free MicroProfile REST Client engine against a JDK HTTP server. */
class MicroProfileRestClientTest {
    private static HttpServer server;
    private static URI base;

    public interface Api {
        @GET
        @Path("/echo/{id}")
        String echo(@PathParam("id") String id, @QueryParam("q") List<String> q, @HeaderParam("X-Arg") String arg);

        @POST
        @Path("/post")
        String post(String body);

        @GET
        @Path("/missing")
        String missing();

        @GET
        @Path("/missing")
        Response missingResponse();

        @GET
        @Path("/echo/async")
        CompletionStage<String> async();

        @GET
        @Path("/computed")
        @ClientHeaderParam(name = "X-Computed", value = "{compute}")
        String computed();

        default String compute() {
            return "calculated";
        }
    }

    public interface Broken {
        @GET
        @Path("/{a}")
        String get();
    }

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            String query = exchange.getRequestURI().getRawQuery();
            byte[] body;
            int status = 200;
            if (path.equals("/missing")) {
                status = 404;
                body = "nothing".getBytes(StandardCharsets.UTF_8);
            } else if (path.equals("/post")) {
                body = ("got:" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                        + ":" + exchange.getRequestHeaders().getFirst("Content-Type")).getBytes(StandardCharsets.UTF_8);
            } else {
                body = (path + "?" + query + "|" + exchange.getRequestHeaders().getFirst("X-Arg") + "|"
                        + exchange.getRequestHeaders().getFirst("X-Computed")).getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static RestClientBuilder builder() {
        return RestClientBuilder.newBuilder().baseUri(base);
    }

    @Test
    void sendsPathQueryAndHeaders() {
        Api api = builder().build(Api.class);
        assertEquals("/echo/7?q=a&q=b|hello|null", api.echo("7", List.of("a", "b"), "hello"));
    }

    @Test
    void queryStyles() throws Exception {
        Api array = builder().queryParamStyle(QueryParamStyle.ARRAY_PAIRS).build(Api.class);
        assertTrue(array.echo("1", List.of("a", "b"), null).startsWith("/echo/1?q[]=a&q[]=b"));
        Api comma = builder().queryParamStyle(QueryParamStyle.COMMA_SEPARATED).build(Api.class);
        assertTrue(comma.echo("1", List.of("a", "b"), null).startsWith("/echo/1?q=a,b"));
    }

    @Test
    void writesEntityWithDefaultContentType() {
        assertEquals("got:hello:application/json", builder().build(Api.class).post("hello"));
    }

    @Test
    void defaultMapperThrowsForErrors() {
        Api api = builder().build(Api.class);
        WebApplicationException failure = assertThrows(WebApplicationException.class, api::missing);
        assertEquals(404, failure.getResponse().getStatus());
        assertEquals("nothing", failure.getResponse().readEntity(String.class));
        assertThrows(WebApplicationException.class, api::missingResponse);
    }

    @Test
    void asyncRunsOnAnotherThread() throws Exception {
        String result = builder().build(Api.class).async().toCompletableFuture().get();
        assertTrue(result.startsWith("/echo/async"));
    }

    @Test
    void computedHeaderFromDefaultMethod() {
        assertTrue(builder().build(Api.class).computed().endsWith("|calculated"));
    }

    @Test
    void closeableProxy() throws IOException {
        Api api = builder().build(Api.class);
        ((Closeable) api).close();
        assertThrows(IllegalStateException.class, () -> api.echo("1", List.of(), null));
    }

    @Test
    void definitionErrorsFailTheBuild() {
        assertThrows(RestClientDefinitionException.class, () -> builder().build(Broken.class));
        assertThrows(IllegalStateException.class, () -> RestClientBuilder.newBuilder().build(Api.class));
    }
}
