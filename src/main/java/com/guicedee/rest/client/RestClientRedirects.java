// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client;

import com.guicedee.rest.client.RestClientTransport.Options;
import com.guicedee.rest.client.RestClientTransport.Request;
import com.guicedee.rest.client.RestClientTransport.Response;
import io.smallrye.mutiny.Uni;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Redirect policy for the single-exchange transport entry point. */
final class RestClientRedirects {
    private static final int DEFAULT_MAX_REDIRECTS = 16;

    private RestClientRedirects() {}

    static Uni<Response> exchange(RestClientTransport transport, Request request, Options options) {
        int limit = options.maxRedirects() == 0 ? DEFAULT_MAX_REDIRECTS : options.maxRedirects();
        return exchange(transport, request, options.followRedirects() ? limit : 0);
    }

    private static Uni<Response> exchange(RestClientTransport transport, Request request, int remaining) {
        Uni<Response> response = transport.exchange(request);
        if (remaining == 0) return response;
        return response.flatMap(received -> {
            Request next = redirect(request, received);
            return next == null ? Uni.createFrom().item(received) : exchange(transport, next, remaining - 1);
        });
    }

    private static Request redirect(Request request, Response response) {
        if (response.location() == null) return null;
        String method = switch (response.status()) {
            case 303 -> "GET";
            case 301, 302, 307, 308 -> request.method().equals("GET") ? "GET" : null;
            default -> null;
        };
        if (method == null) return null;

        String scheme = request.tls() ? "https" : "http";
        URI origin = URI.create(scheme + "://" + request.host() + ":" + request.port());
        URI current = URI.create(origin + request.requestTarget());
        URI reference = URI.create(response.location());
        URI target = resolve(current, origin, reference);
        boolean tls = "https".equalsIgnoreCase(target.getScheme());
        if (!tls && !"http".equalsIgnoreCase(target.getScheme())) return null;
        String host = target.getHost();
        if (host == null || target.getRawUserInfo() != null || target.getPort() > 65535) {
            throw new IllegalArgumentException("Invalid HTTP redirect authority");
        }
        int port = RestClientTarget.portOrDefault(target, tls);
        boolean sameOrigin = request.tls() == tls && request.host().equalsIgnoreCase(host) && request.port() == port;
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.putAll(request.headers());
        List.of("Cookie", "Content-Length", "Transfer-Encoding", "Host").forEach(headers::remove);
        if (!sameOrigin) {
            headers.remove("Authorization");
            headers.remove("Proxy-Authorization");
        }
        String path = target.getRawPath();
        if (path.isEmpty()) path = "/";
        if (target.getRawQuery() != null) path += "?" + target.getRawQuery();
        return new Request(
                method, host, port, tls, path, List.of(), Map.copyOf(headers), null, request.timeoutMillis());
    }

    private static URI resolve(URI current, URI origin, URI reference) {
        // URI.resolve replaces the last path segment for a query-only reference.
        if (reference.getScheme() == null
                && reference.getRawAuthority() == null
                && reference.getRawPath().isEmpty()) {
            String query = reference.getRawQuery() == null ? current.getRawQuery() : reference.getRawQuery();
            return URI.create(origin + current.getRawPath() + (query == null ? "" : "?" + query));
        }
        return current.resolve(reference).normalize();
    }
}
