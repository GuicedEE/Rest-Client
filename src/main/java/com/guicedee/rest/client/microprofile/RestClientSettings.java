// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.ProcessingException;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.ext.QueryParamStyle;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

import javax.net.ssl.HostnameVerifier;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * What the annotation and the MicroProfile Config properties of one {@code @RegisterRestClient} interface say, read
 * once. A dependent injection builds a client every time; reading a dozen properties, loading the key stores and
 * creating the hostname verifier for each of them is work whose answer does not change, so it is done for the
 * interface and every client is built from the result.
 *
 * <p>The answer stays valid while the configuration it was read from is the same one, see {@link ConfigAccess#source},
 * and until {@link RestClientFactory#reset()} is called, which is what a container does when its context is destroyed.
 * Failures are never remembered: an interface with a faulty property fails every injection until it is corrected.</p>
 */
final class RestClientSettings {
    private static final Map<Class<?>, RestClientSettings> CACHE = new ConcurrentHashMap<>();

    /** A provider class named in the configuration, with the priority it is registered at, if one is configured. */
    private record Provider(Class<?> type, Integer priority) {}

    private final Object source;
    private final URI uri;
    private final URI annotationUri;
    private final String url;
    private final List<Provider> providers;
    private final Long connectTimeout;
    private final Long readTimeout;
    private final Boolean followRedirects;
    private final String proxyHost;
    private final int proxyPort;
    private final QueryParamStyle queryParamStyle;
    private final HostnameVerifier hostnameVerifier;
    private final boolean disableDefaultMapper;
    private final KeyStore trustStore;
    private final KeyStore keyStore;
    private final String keyStorePassword;

    private RestClientSettings(Object source, Class<?> api) {
        this.source = source;
        Props props = new Props(api);
        Optional<String> uri = props.value("uri");
        Optional<String> url = props.value("url");
        this.uri = uri.map(value -> URI.create(value.trim())).orElse(null);
        this.url = uri.isEmpty() ? url.map(String::trim).orElse(null) : null;
        RegisterRestClient registration = api.getAnnotation(RegisterRestClient.class);
        this.annotationUri = uri.isEmpty() && url.isEmpty() && registration != null && !registration.baseUri().isEmpty()
                ? URI.create(registration.baseUri()) : null;
        List<Provider> providers = new ArrayList<>();
        props.value("providers").ifPresent(list -> {
            for (String name : list.split(",")) {
                String className = name.trim();
                if (className.isEmpty()) continue;
                Class<?> provider = RestClientFactory.load(api, className);
                Optional<String> priority = props.value("providers/" + className + "/priority");
                providers.add(new Provider(provider, priority.map(value -> Integer.valueOf(value.trim())).orElse(null)));
            }
        });
        this.providers = List.copyOf(providers);
        this.connectTimeout = props.value("connectTimeout").map(value -> Long.valueOf(value.trim())).orElse(null);
        this.readTimeout = props.value("readTimeout").map(value -> Long.valueOf(value.trim())).orElse(null);
        this.followRedirects = props.value("followRedirects").map(value -> Boolean.valueOf(value.trim())).orElse(null);
        String host = null;
        int port = 0;
        Optional<String> proxy = props.value("proxyAddress");
        if (proxy.isPresent()) {
            String address = proxy.get().trim();
            int colon = address.lastIndexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("The proxy address must be host:port, not " + address);
            host = address.substring(0, colon);
            port = Integer.parseInt(address.substring(colon + 1));
        }
        this.proxyHost = host;
        this.proxyPort = port;
        this.queryParamStyle = props.value("queryParamStyle")
                .map(value -> QueryParamStyle.valueOf(value.trim().toUpperCase())).orElse(null);
        this.hostnameVerifier = props.value("hostnameVerifier").map(value -> verifier(api, value.trim())).orElse(null);
        // The global switch is answered here as well, so building the client does not look it up again.
        this.disableDefaultMapper = props.value("disableDefaultMapper").map(value -> Boolean.parseBoolean(value.trim()))
                .orElseGet(() -> ConfigAccess.flag(GuicedRestClientBuilder.DISABLE_DEFAULT_MAPPER));
        this.trustStore = props.value("trustStore").map(location -> store(api, location.trim(),
                props.value("trustStoreType").orElse("JKS"), props.value("trustStorePassword").orElse(null))).orElse(null);
        Optional<String> keyLocation = props.value("keyStore");
        String password = keyLocation.isPresent() ? props.value("keyStorePassword").orElse(null) : null;
        this.keyStorePassword = password;
        this.keyStore = keyLocation.map(location -> store(api, location.trim(),
                props.value("keyStoreType").orElse("JKS"), password)).orElse(null);
    }

    /** The settings of the interface, read now when they were not yet or when the configuration is another one. */
    static RestClientSettings of(Class<?> api) {
        Object source = ConfigAccess.source();
        RestClientSettings settings = CACHE.get(api);
        if (settings == null || settings.source != source) {
            settings = new RestClientSettings(source, api);
            CACHE.put(api, settings);
        }
        return settings;
    }

    static void clear() {
        CACHE.clear();
    }

    /** Applies what the interface configures to a builder, as the specification says an injected client is built. */
    void apply(RestClientBuilder builder, Class<?> api) {
        if (uri != null) {
            builder.baseUri(uri);
        } else if (url != null) {
            try {
                builder.baseUrl(new java.net.URL(url));
            } catch (java.net.MalformedURLException failure) {
                throw new IllegalArgumentException("The url of " + api.getName() + " is not valid: " + url, failure);
            }
        } else if (annotationUri != null) {
            builder.baseUri(annotationUri);
        }
        for (Provider provider : providers) {
            if (provider.priority() != null) builder.register(provider.type(), provider.priority());
            else builder.register(provider.type());
        }
        if (connectTimeout != null) builder.connectTimeout(connectTimeout, TimeUnit.MILLISECONDS);
        if (readTimeout != null) builder.readTimeout(readTimeout, TimeUnit.MILLISECONDS);
        if (followRedirects != null) builder.followRedirects(followRedirects);
        if (proxyHost != null) builder.proxyAddress(proxyHost, proxyPort);
        if (queryParamStyle != null) builder.queryParamStyle(queryParamStyle);
        if (hostnameVerifier != null) builder.hostnameVerifier(hostnameVerifier);
        builder.property(GuicedRestClientBuilder.DISABLE_DEFAULT_MAPPER, disableDefaultMapper);
        if (trustStore != null) builder.trustStore(trustStore);
        if (keyStore != null) builder.keyStore(keyStore, keyStorePassword);
    }

    private static HostnameVerifier verifier(Class<?> api, String className) {
        try {
            return (HostnameVerifier) RestClientFactory.load(api, className).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new ProcessingException("Cannot create the hostname verifier " + className, failure);
        }
    }

    private static KeyStore store(Class<?> api, String location, String type, String password) {
        try (InputStream in = open(api, location)) {
            KeyStore store = KeyStore.getInstance(type);
            store.load(in, password == null ? null : password.toCharArray());
            return store;
        } catch (IOException | GeneralSecurityException failure) {
            throw new ProcessingException("Cannot load the key store " + location, failure);
        }
    }

    private static InputStream open(Class<?> api, String location) throws IOException {
        String path = location;
        if (path.startsWith("classpath:")) {
            String resource = path.substring("classpath:".length());
            if (resource.startsWith("/")) resource = resource.substring(1);
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            InputStream in = loader == null ? null : loader.getResourceAsStream(resource);
            if (in == null) in = api.getClassLoader().getResourceAsStream(resource);
            if (in == null) throw new IOException("The class path resource " + resource + " was not found");
            return in;
        }
        if (path.startsWith("file:")) path = Path.of(URI.create(path)).toString();
        return Files.newInputStream(Path.of(path));
    }

    /** The MicroProfile Config lookups of one interface: the interface name first, then the config key. */
    static final class Props {
        private final String[] prefixes;

        Props(Class<?> api) {
            RegisterRestClient registration = api.getAnnotation(RegisterRestClient.class);
            String key = registration == null ? "" : registration.configKey();
            // The specification gives the fully qualified interface name precedence over the config key.
            this.prefixes = key.isEmpty() ? new String[] {api.getName()} : new String[] {api.getName(), key};
        }

        Optional<String> value(String suffix) {
            for (String prefix : prefixes) {
                Optional<String> value = ConfigAccess.value(prefix + "/mp-rest/" + suffix);
                if (value.isPresent()) return value;
            }
            return Optional.empty();
        }
    }
}
