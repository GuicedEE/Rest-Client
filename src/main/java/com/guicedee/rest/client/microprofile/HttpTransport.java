// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.ProcessingException;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The wire. One JDK {@link HttpClient} serves every client built with the same transport settings, so building a
 * client per call does not multiply connection pools or selector threads. That holds for a client with a custom SSL
 * context, trust material or hostname verifier as well: {@link Tls} hands out one context per material, so clients
 * built from the same material have the same settings. The clients are kept in a bounded cache, so distinct material
 * does not accumulate HTTP clients without limit; one that is evicted is reclaimed when no client uses it any more.
 */
final class HttpTransport {
    /** The settings that decide which HttpClient is used. */
    record Settings(long connectTimeoutMillis, long readTimeoutMillis, boolean followRedirects, String proxyHost,
                    int proxyPort, SSLContext sslContext, boolean hostnameVerified) {
        Settings withoutRead() {
            return new Settings(connectTimeoutMillis, 0, followRedirects, proxyHost, proxyPort, sslContext,
                    hostnameVerified);
        }
    }

    /** Headers the JDK client does not let a caller set. */
    private static final Set<String> RESTRICTED = Set.of("connection", "content-length", "expect", "host", "upgrade");
    private static final BoundedCache<Settings, HttpClient> SHARED = new BoundedCache<>(32);

    private final HttpClient client;
    private final Duration readTimeout;

    HttpTransport(Settings settings) {
        this.readTimeout = settings.readTimeoutMillis() > 0 ? Duration.ofMillis(settings.readTimeoutMillis()) : null;
        Settings key = settings.withoutRead();
        this.client = SHARED.get(key, HttpTransport::create);
    }

    static void clear() {
        SHARED.clear();
    }

    private static HttpClient create(Settings settings) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(settings.followRedirects() ? HttpClient.Redirect.NORMAL : HttpClient.Redirect.NEVER);
        if (settings.connectTimeoutMillis() > 0) {
            builder.connectTimeout(Duration.ofMillis(settings.connectTimeoutMillis()));
        }
        if (settings.proxyHost() != null) {
            builder.proxy(ProxySelector.of(new InetSocketAddress(settings.proxyHost(), settings.proxyPort())));
        }
        if (settings.sslContext() != null) {
            builder.sslContext(settings.sslContext());
            SSLParameters parameters = new SSLParameters();
            if (settings.hostnameVerified()) {
                // The verifier attached to the context decides; the JDK check would reject what it accepts.
                parameters.setEndpointIdentificationAlgorithm(null);
            }
            builder.sslParameters(parameters);
        }
        return builder.build();
    }

    /** A response whose entity has not been read. */
    record Reply(int status, HeaderMap<String> headers, InputStream body) {}

    Reply send(String method, URI uri, HeaderMap<?> headers, byte[] body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri);
        for (Map.Entry<String, ? extends List<?>> entry : headers.entrySet()) {
            String name = entry.getKey();
            if (RESTRICTED.contains(name.toLowerCase(Locale.ROOT))) continue;
            for (Object value : entry.getValue()) request.header(name, HeaderMap.text(value));
        }
        if (readTimeout != null) request.timeout(readTimeout);
        HttpRequest.BodyPublisher publisher = body == null || body.length == 0
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
        request.method(method, publisher);
        try {
            HttpResponse<InputStream> response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            HeaderMap<String> received = new HeaderMap<>();
            for (Map.Entry<String, List<String>> entry : response.headers().map().entrySet()) {
                String name = entry.getKey();
                if (name == null || name.startsWith(":")) continue;
                received.put(name, new java.util.ArrayList<>(entry.getValue()));
            }
            return new Reply(response.statusCode(), received, response.body());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ProcessingException(interrupted);
        } catch (IOException | IllegalArgumentException failure) {
            throw new ProcessingException(failure);
        }
    }
}
