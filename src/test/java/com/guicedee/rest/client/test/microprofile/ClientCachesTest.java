// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.ParamConverter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a client remembers between calls: the converter a provider offered for a parameter, the body reader that
 * was selected for a type and a media type, and the HTTP clients behind clients built with TLS material.
 */
class ClientCachesTest {
    private static HttpServer server;
    private static URI base;

    public record Tag(String name) {}

    public record Widget(String text) {}

    public interface Api {
        @GET
        @Path("/echo")
        String echo(@QueryParam("v") Tag tag);

        @GET
        @Path("/echo")
        String echoAll(@QueryParam("v") List<Tag> tags);

        @GET
        @Path("/echo")
        String echoText(@QueryParam("v") String text);

        @GET
        @Path("/widget/{kind}")
        Widget widget(@PathParam("kind") String kind);
    }

    /** Counts how often it is asked, which is what a cache must keep to once per parameter and type. */
    public static class TagConverters implements ParamConverterProvider {
        final AtomicInteger asked = new AtomicInteger();

        @Override
        @SuppressWarnings("unchecked")
        public <T> ParamConverter<T> getConverter(Class<T> rawType, Type genericType, Annotation[] annotations) {
            asked.incrementAndGet();
            if (rawType != Tag.class) return null;
            return (ParamConverter<T>) new ParamConverter<Tag>() {
                @Override public Tag fromString(String value) { return new Tag(value); }
                @Override public String toString(Tag value) { return "tag-" + value.name(); }
            };
        }
    }

    public static class WidgetReader implements MessageBodyReader<Widget> {
        final AtomicInteger asked = new AtomicInteger();

        @Override
        public boolean isReadable(Class<?> type, Type genericType, Annotation[] annotations, MediaType mediaType) {
            asked.incrementAndGet();
            return type == Widget.class;
        }

        @Override
        public Widget readFrom(Class<Widget> type, Type genericType, Annotation[] annotations, MediaType mediaType,
                               MultivaluedMap<String, String> httpHeaders, InputStream entityStream) throws IOException {
            return new Widget(new String(entityStream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            String query = exchange.getRequestURI().getRawQuery();
            byte[] body = (path.startsWith("/echo") ? String.valueOf(query) : "widget").getBytes(StandardCharsets.UTF_8);
            String type = path.endsWith("/json") ? "application/json" : "text/plain";
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(200, body.length);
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

    @Test
    void converterIsResolvedOncePerParameterAndType() {
        TagConverters converters = new TagConverters();
        Api api = RestClientBuilder.newBuilder().baseUri(base).register(converters).build(Api.class);
        for (int i = 0; i < 20; i++) {
            assertEquals("v=tag-one", api.echo(new Tag("one")));
            assertEquals("v=tag-a&v=tag-b", api.echoAll(List.of(new Tag("a"), new Tag("b"))));
        }
        // once for the scalar parameter and once for the list of tags, however often they were called
        assertEquals(2, converters.asked.get());
    }

    @Test
    void aTypeNoProviderConvertsIsAskedOnceToo() {
        TagConverters converters = new TagConverters();
        Api api = RestClientBuilder.newBuilder().baseUri(base).register(converters).build(Api.class);
        for (int i = 0; i < 20; i++) assertEquals("v=plain", api.echoText("plain"));
        assertEquals(1, converters.asked.get());
    }

    @Test
    void readerIsSelectedOncePerTypeAndMediaType() {
        WidgetReader reader = new WidgetReader();
        Api api = RestClientBuilder.newBuilder().baseUri(base).register(reader).build(Api.class);
        for (int i = 0; i < 20; i++) {
            assertEquals("widget", api.widget("plain").text());
            assertEquals("widget", api.widget("json").text());
        }
        // text/plain and application/json, each decided once
        assertEquals(2, reader.asked.get());
    }

    private static int clientThreads() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().startsWith("HttpClient-") && thread.getName().endsWith("-SelectorManager")) count++;
        }
        return count;
    }

    @Test
    void httpClientsForDistinctTlsMaterialStayBounded() throws Exception {
        int before = clientThreads();
        for (int i = 0; i < 150; i++) {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            // nothing keeps the client built here; only what the caches keep can hold its JDK HTTP client
            RestClientBuilder.newBuilder().baseUri(base).trustStore(store).build(Api.class);
        }
        long deadline = System.nanoTime() + 60_000_000_000L;
        int held;
        do {
            System.gc();
            Thread.sleep(200);
            held = clientThreads() - before;
        } while (held > 40 && System.nanoTime() < deadline);
        // 150 distinct materials; the caches keep a few dozen clients, not one per material
        assertTrue(held <= 40, "JDK HTTP clients still held after 150 builds with distinct trust stores: " + held);
    }
}
