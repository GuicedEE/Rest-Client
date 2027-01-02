// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.guicedee.rest.client.microprofile.RestClientFactory;
import jakarta.ws.rs.GET;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.spi.ConfigProviderResolver;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.junit.jupiter.api.Test;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What one injection of a {@code @RestClient} costs: the MicroProfile Config lookups, the key store loads, the JDK
 * HTTP clients (each owns a selector thread) and the bytes allocated. The interface configuration and the TLS material
 * are resolved once per interface, so a dependent injection costs a fraction of what it did when every injection read
 * them again. The figures are printed, and written to {@code target/injection-cost.txt}, so a change in them shows.
 */
class InjectionCostTest {
    private static final int WARM_UP = 100;
    private static final int INJECTIONS = 300;

    @RegisterRestClient(baseUri = "http://127.0.0.1:1")
    public interface Plain {
        @GET
        String hello();
    }

    @RegisterRestClient(baseUri = "http://127.0.0.1:1")
    public interface Secured {
        @GET
        String hello();
    }

    public static class AcceptAll implements HostnameVerifier {
        @Override
        public boolean verify(String host, SSLSession session) {
            return true;
        }
    }

    /** Counts the lookups that concern the client configuration; the rest of the Config machinery is not the factory. */
    private static final class CountingSource implements ConfigSource {
        final Map<String, String> values = new HashMap<>();
        final AtomicInteger lookups = new AtomicInteger();

        @Override public Set<String> getPropertyNames() { return values.keySet(); }
        @Override public String getValue(String name) {
            if (name.contains("/mp-rest/") || name.startsWith("microprofile.rest.client.")) lookups.incrementAndGet();
            return values.get(name);
        }
        @Override public String getName() { return "injection-cost"; }
        @Override public int getOrdinal() { return 900; }
    }

    /** Counts the class path resources read through it, which is how the factory opens a {@code classpath:} store. */
    private static final class CountingLoader extends URLClassLoader {
        final AtomicInteger resourceReads = new AtomicInteger();

        CountingLoader(URL root, ClassLoader parent) {
            super(new URL[] {root}, parent);
        }

        @Override public java.io.InputStream getResourceAsStream(String name) {
            if (name.endsWith(".p12")) resourceReads.incrementAndGet();
            return super.getResourceAsStream(name);
        }
    }

    private record Figures(String scenario, double lookups, double storeLoads, int clientThreads, double bytes, double micros) {
        String line() {
            return String.format("%-8s per injection: config lookups %.2f, key store loads %.2f, bytes allocated %.0f, "
                            + "time %.1f us; JDK HTTP client threads held by %d injections: %d",
                    scenario, lookups, storeLoads, bytes, micros, WARM_UP + INJECTIONS, clientThreads);
        }
    }

    private static int clientThreads() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().startsWith("HttpClient-") && thread.getName().endsWith("-SelectorManager")) count++;
        }
        return count;
    }

    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
                .getThreadAllocatedBytes(Thread.currentThread().threadId());
    }

    private static Figures measure(String scenario, Class<?> api, CountingSource source, CountingLoader loader) {
        int threadsBefore = clientThreads();
        // every client is kept, so none of the JDK HTTP clients behind them can be reclaimed while the threads are counted
        List<Object> held = new ArrayList<>(WARM_UP + INJECTIONS);
        for (int i = 0; i < WARM_UP; i++) held.add(RestClientFactory.create(api));
        int lookupsBefore = source.lookups.get();
        int readsBefore = loader.resourceReads.get();
        long bytesBefore = allocated();
        long started = System.nanoTime();
        for (int i = 0; i < INJECTIONS; i++) held.add(RestClientFactory.create(api));
        long nanos = System.nanoTime() - started;
        long bytes = allocated() - bytesBefore;
        int threads = clientThreads() - threadsBefore;
        assertEquals(WARM_UP + INJECTIONS, held.size());
        return new Figures(scenario, (source.lookups.get() - lookupsBefore) / (double) INJECTIONS,
                (loader.resourceReads.get() - readsBefore) / (double) INJECTIONS, threads,
                bytes / (double) INJECTIONS, nanos / 1000.0 / INJECTIONS);
    }

    @Test
    void injectionCostIsMeasuredAndBounded() throws Exception {
        Path directory = Files.createTempDirectory("injection-cost");
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        try (OutputStream out = Files.newOutputStream(directory.resolve("empty.p12"))) {
            store.store(out, "changeit".toCharArray());
        }
        CountingSource source = new CountingSource();
        String plain = Plain.class.getName() + "/mp-rest/";
        source.values.put(plain + "connectTimeout", "2000");
        source.values.put(plain + "readTimeout", "5000");
        source.values.put(plain + "followRedirects", "true");
        String secured = Secured.class.getName() + "/mp-rest/";
        source.values.put(secured + "connectTimeout", "2000");
        source.values.put(secured + "readTimeout", "5000");
        source.values.put(secured + "hostnameVerifier", AcceptAll.class.getName());
        source.values.put(secured + "trustStore", "classpath:empty.p12");
        source.values.put(secured + "trustStoreType", "PKCS12");
        source.values.put(secured + "trustStorePassword", "changeit");

        com.guicedee.client.IGuiceContext.registerModule("com.guicedee.rest.client.test");
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        CountingLoader loader = new CountingLoader(directory.toUri().toURL(), original);
        ConfigProviderResolver resolver = ConfigProviderResolver.instance();
        Config config = resolver.getBuilder().forClassLoader(loader).addDefaultSources().withSources(source).build();
        resolver.registerConfig(config, loader);
        Thread.currentThread().setContextClassLoader(loader);
        Figures plainFigures;
        Figures securedFigures;
        try {
            assertNotNull(RestClientFactory.create(Plain.class));
            plainFigures = measure("plain", Plain.class, source, loader);
            securedFigures = measure("secured", Secured.class, source, loader);
        } finally {
            Thread.currentThread().setContextClassLoader(original);
            resolver.releaseConfig(config);
            loader.close();
        }
        String report = plainFigures.line() + System.lineSeparator() + securedFigures.line() + System.lineSeparator();
        System.out.print("INJECTION-COST " + report);
        Path target = Path.of("target");
        if (Files.isDirectory(target)) Files.writeString(target.resolve("injection-cost.txt"), report);

        // Resolved once for the interface: none of the configuration is read again by a later injection.
        assertTrue(plainFigures.lookups() < 0.5, report);
        assertTrue(securedFigures.lookups() < 0.5, report);
        assertTrue(securedFigures.storeLoads() < 0.5, report);
        assertTrue(loader.resourceReads.get() <= 1, "the key store is loaded once for the interface, not per client");
        // The clients with a hostname verifier and trust store share one JDK client, not one each.
        assertTrue(securedFigures.clientThreads() <= 2, report);
    }
}
