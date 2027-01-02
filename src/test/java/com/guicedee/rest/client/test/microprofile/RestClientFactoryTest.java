// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.guicedee.client.IGuiceContext;
import com.guicedee.rest.client.microprofile.RestClientFactory;
import com.sun.net.httpserver.HttpServer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.spi.ConfigProviderResolver;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @RegisterRestClient
    public interface Resettable {
        @GET
        String hello();
    }

    @RegisterRestClient
    public interface Replaced {
        @GET
        String hello();
    }

    /** Not registered, so Guice never binds it: this is the scope the CDI module would bind. */
    @ApplicationScoped
    public interface NeedsCdi {
        @GET
        String hello();
    }

    @Test
    void settingsAreReadOnceUntilReset() {
        String property = Resettable.class.getName() + "/mp-rest/uri";
        try {
            System.setProperty(property, address() + "/first");
            assertEquals("hello from /first", RestClientFactory.create(Resettable.class).hello());
            System.setProperty(property, address() + "/second");
            // read once for the interface: the later value is not looked up by the next client
            assertEquals("hello from /first", RestClientFactory.create(Resettable.class).hello());
            RestClientFactory.reset();
            assertEquals("hello from /second", RestClientFactory.create(Resettable.class).hello());
        } finally {
            System.clearProperty(property);
            RestClientFactory.reset();
        }
    }

    @Test
    void destroyingTheContextReleasesTheSettings() {
        String property = Resettable.class.getName() + "/mp-rest/uri";
        try {
            System.setProperty(property, address() + "/before");
            assertEquals("hello from /before", RestClientFactory.create(Resettable.class).hello());
            System.setProperty(property, address() + "/after");
            // the context's pre-destroy services run, one of which releases the settings of the MicroProfile clients
            IGuiceContext.instance().destroy();
            assertEquals("hello from /after", RestClientFactory.create(Resettable.class).hello());
        } finally {
            System.clearProperty(property);
            RestClientFactory.reset();
        }
    }

    @Test
    void anotherConfigurationIsReadAgain() {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        ConfigProviderResolver resolver = ConfigProviderResolver.instance();
        ClassLoader loader = new ClassLoader(original) {};
        IGuiceContext.registerModule("com.guicedee.rest.client.test");
        String key = Replaced.class.getName() + "/mp-rest/uri";
        Config first = resolver.getBuilder().forClassLoader(loader).addDefaultSources()
                .withSources(source(key, address() + "/one")).build();
        Config second = resolver.getBuilder().forClassLoader(loader).addDefaultSources()
                .withSources(source(key, address() + "/two")).build();
        try {
            Thread.currentThread().setContextClassLoader(loader);
            resolver.registerConfig(first, loader);
            assertEquals("hello from /one", RestClientFactory.create(Replaced.class).hello());
            resolver.releaseConfig(first);
            resolver.registerConfig(second, loader);
            // no reset: the configuration the settings were read from is gone, so they are read again
            assertEquals("hello from /two", RestClientFactory.create(Replaced.class).hello());
        } finally {
            Thread.currentThread().setContextClassLoader(original);
            resolver.releaseConfig(second);
            RestClientFactory.reset();
        }
    }

    private static ConfigSource source(String key, String value) {
        return new ConfigSource() {
            @Override public Set<String> getPropertyNames() { return Set.of(key); }
            @Override public String getValue(String name) { return key.equals(name) ? value : null; }
            @Override public String getName() { return "test"; }
            @Override public int getOrdinal() { return 900; }
        };
    }

    @Test
    void cdiScopeWithoutTheCdiModuleSaysSo() {
        RestClientDefinitionException failure = assertThrows(RestClientDefinitionException.class,
                () -> RestClientFactory.scope(NeedsCdi.class));
        String message = failure.getMessage();
        assertTrue(message.contains(NeedsCdi.class.getName()), message);
        assertTrue(message.contains(ApplicationScoped.class.getName()), message);
        assertTrue(message.contains("com.guicedee:cdi"), message);
    }

    @Test
    void cdiScopeFromThePropertyWithoutTheCdiModuleSaysSo() {
        String property = Plain.class.getName() + "/mp-rest/scope";
        System.setProperty(property, ApplicationScoped.class.getName());
        try {
            RestClientDefinitionException failure = assertThrows(RestClientDefinitionException.class,
                    () -> RestClientFactory.scope(Plain.class));
            assertTrue(failure.getMessage().contains("scope property"), failure.getMessage());
        } finally {
            System.clearProperty(property);
        }
    }
}
