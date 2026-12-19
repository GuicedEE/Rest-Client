// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client;

import io.smallrye.mutiny.Uni;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Transport for an explicitly configured REST client. Each exchange sends one HTTP request. */
@FunctionalInterface
public interface RestClientTransport {
    Uni<Response> exchange(Request request);

    record Parameter(String name, String value) {}

    /** The transport owns deadlines, TLS verification and cancellation of its resources. */
    record Request(
            String method,
            String host,
            int port,
            boolean tls,
            String path,
            List<Parameter> query,
            Map<String, String> headers,
            byte[] body,
            int timeoutMillis) {
        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Request request)) {
                return false;
            }
            if (port != request.port || tls != request.tls || timeoutMillis != request.timeoutMillis) {
                return false;
            }
            if (!Objects.equals(method, request.method) || !Objects.equals(host, request.host)
                    || !Objects.equals(path, request.path)) {
                return false;
            }
            return Objects.equals(query, request.query) && Objects.equals(headers, request.headers)
                    && Arrays.equals(body, request.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(method, host, port, tls, path, query, headers, Arrays.hashCode(body), timeoutMillis);
        }

        @Override
        public String toString() {
            return "Request[method=" + method + ", host=" + host + ", port=" + port + ", tls=" + tls
                    + ", path=" + path + ", query=" + query + ", headers=" + headers
                    + ", body=" + describeBody(body) + ", timeoutMillis=" + timeoutMillis + "]";
        }

        /** Returns the origin-form request target with any additional query parameters encoded. */
        public String requestTarget() {
            var target = new StringBuilder(path.isEmpty() ? "/" : path);
            char separator = path.indexOf('?') >= 0 ? '&' : '?';
            for (Parameter parameter : query) {
                target.append(separator)
                        .append(encode(parameter.name()))
                        .append('=')
                        .append(encode(parameter.value()));
                separator = '&';
            }
            return target.toString();
        }

        private static String encode(String value) {
            return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
        }
    }

    /** The first Location field, when present, is used by the client's redirect policy. */
    record Response(int status, String statusMessage, byte[] body, String location) {
        public Response(int status, String statusMessage, byte[] body) {
            this(status, statusMessage, body, null);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Response response)) {
                return false;
            }
            return status == response.status && Objects.equals(statusMessage, response.statusMessage)
                    && Objects.equals(location, response.location) && Arrays.equals(body, response.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(status, statusMessage, Arrays.hashCode(body), location);
        }

        @Override
        public String toString() {
            return "Response[status=" + status + ", statusMessage=" + statusMessage
                    + ", body=" + describeBody(body) + ", location=" + location + "]";
        }
    }

    private static String describeBody(byte[] body) {
        // Body data can contain credentials or other sensitive values.
        return body == null ? "null" : body.length + " bytes";
    }

    /**
     * Explicit wire defaults for a client that does not use the Vert.x endpoint registry.
     * A zero redirect limit selects the Vert.x default of 16 when redirects are enabled.
     * Forced TLS applies to the initial request. Each redirect uses its destination scheme.
     */
    record Options(
            int timeoutMillis,
            String accept,
            String contentType,
            boolean forceTls,
            boolean followRedirects,
            int maxRedirects) {
        public Options(int timeoutMillis, String accept, String contentType) {
            this(timeoutMillis, accept, contentType, false, true, 0);
        }

        public Options {
            if (maxRedirects < 0) throw new IllegalArgumentException("maxRedirects must be nonnegative");
        }
    }
}
