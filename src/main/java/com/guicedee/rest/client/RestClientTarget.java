// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client;

import java.net.URI;
import java.util.function.BiConsumer;

record RestClientTarget(URI uri, String host, int port, boolean tls, String path) {
    static RestClientTarget parse(String url, boolean forceTls) {
        var uri = URI.create(url);
        String host = uri.getHost();
        String path = uri.getRawPath() != null ? uri.getRawPath() : "/";
        if (host == null || host.isEmpty()) {
            host = "localhost";
            path = url.startsWith("/") ? url : "/" + url;
            int queryStart = path.indexOf('?');
            if (queryStart >= 0) path = path.substring(0, queryStart);
        }
        boolean tls = "https".equalsIgnoreCase(uri.getScheme()) || forceTls;
        return new RestClientTarget(uri, host, portOrDefault(uri, tls), tls, path);
    }

    static int portOrDefault(URI uri, boolean tls) {
        int port = uri.getPort();
        if (port != -1) {
            return port;
        }
        return tls ? 443 : 80;
    }

    void forEachQuery(BiConsumer<String, String> consumer) {
        String query = uri.getQuery();
        if (query == null || query.isEmpty()) return;
        for (String parameter : query.split("&")) {
            String[] pair = parameter.split("=", 2);
            if (pair.length == 2) consumer.accept(pair[0], pair[1]);
        }
    }
}
