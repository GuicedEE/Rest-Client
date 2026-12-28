// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.ProcessingException;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.annotation.RegisterProvider;
import org.eclipse.microprofile.rest.client.ext.QueryParamStyle;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

import javax.net.ssl.HostnameVerifier;
import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Creates a client for an interface annotated with {@code @RegisterRestClient} from its annotation and from MicroProfile
 * Config, the way a container supplies an injected {@code @RestClient}. The properties are looked up under
 * {@code <interface name>/mp-rest/}, then under {@code <configKey>/mp-rest/} when the annotation names a config key.
 * It needs no CDI: the Guice module in this package binds a {@code @RestClient} key to it.
 *
 * <p>The programmatic builder never reads these properties, as the specification requires.</p>
 */
public final class RestClientFactory {
    private static final String DEPENDENT = "jakarta.enterprise.context.Dependent";

    private RestClientFactory() {
    }

    /** Builds a client with the interface's annotation and configuration applied. */
    public static <T> T create(Class<T> api) {
        Props props = new Props(api);
        RestClientBuilder builder = RestClientBuilder.newBuilder();
        applyUri(builder, api, props);
        props.value("providers").ifPresent(list -> {
            for (String name : list.split(",")) {
                String className = name.trim();
                if (className.isEmpty()) continue;
                Class<?> provider = load(api, className);
                Optional<String> priority = props.raw("providers/" + className + "/priority");
                if (priority.isPresent()) builder.register(provider, Integer.parseInt(priority.get().trim()));
                else builder.register(provider);
            }
        });
        props.value("connectTimeout").ifPresent(v -> builder.connectTimeout(Long.parseLong(v.trim()), TimeUnit.MILLISECONDS));
        props.value("readTimeout").ifPresent(v -> builder.readTimeout(Long.parseLong(v.trim()), TimeUnit.MILLISECONDS));
        props.value("followRedirects").ifPresent(v -> builder.followRedirects(Boolean.parseBoolean(v.trim())));
        props.value("proxyAddress").ifPresent(v -> {
            String address = v.trim();
            int colon = address.lastIndexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("The proxy address must be host:port, not " + address);
            builder.proxyAddress(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1)));
        });
        props.value("queryParamStyle").ifPresent(v -> builder.queryParamStyle(QueryParamStyle.valueOf(v.trim().toUpperCase())));
        props.value("hostnameVerifier").ifPresent(v -> builder.hostnameVerifier(verifier(api, v.trim())));
        props.value("disableDefaultMapper").ifPresent(v -> builder.property(GuicedRestClientBuilder.DISABLE_DEFAULT_MAPPER,
                Boolean.parseBoolean(v.trim())));
        props.value("trustStore").ifPresent(location -> builder.trustStore(store(api, location.trim(),
                props.value("trustStoreType").orElse("JKS"), props.value("trustStorePassword").orElse(null))));
        props.value("keyStore").ifPresent(location -> {
            String password = props.value("keyStorePassword").orElse(null);
            builder.keyStore(store(api, location.trim(), props.value("keyStoreType").orElse("JKS"), password), password);
        });
        return builder.build(api);
    }

    /**
     * The scope annotation class for a client interface: the {@code scope} property when set, otherwise a scope
     * annotation on the interface itself, otherwise null, which is the default, dependent scope: every injection gets
     * its own client.
     */
    public static Class<? extends Annotation> scope(Class<?> api) {
        Optional<String> name = new Props(api).value("scope").map(String::trim);
        if (name.isPresent()) {
            return DEPENDENT.equals(name.get()) ? null : load(api, name.get()).asSubclass(Annotation.class);
        }
        for (Annotation annotation : api.getAnnotations()) {
            Class<? extends Annotation> type = annotation.annotationType();
            if (DEPENDENT.equals(type.getName())) return null;
            if (isScope(type)) return type;
        }
        return null;
    }

    /** A scope annotation is a JSR 330 scope or a CDI normal scope; the CDI one is recognised by name, not linked. */
    private static boolean isScope(Class<? extends Annotation> type) {
        for (Annotation meta : type.getAnnotations()) {
            String name = meta.annotationType().getName();
            if ("jakarta.inject.Scope".equals(name) || "jakarta.enterprise.context.NormalScope".equals(name)) return true;
        }
        return false;
    }

    private static void applyUri(RestClientBuilder builder, Class<?> api, Props props) {
        Optional<String> uri = props.value("uri");
        Optional<String> url = props.value("url");
        if (uri.isPresent()) {
            builder.baseUri(URI.create(uri.get().trim()));
        } else if (url.isPresent()) {
            try {
                builder.baseUrl(new java.net.URL(url.get().trim()));
            } catch (java.net.MalformedURLException failure) {
                throw new IllegalArgumentException("The url of " + api.getName() + " is not valid: " + url.get(), failure);
            }
        } else {
            RegisterRestClient registration = api.getAnnotation(RegisterRestClient.class);
            if (registration != null && !registration.baseUri().isEmpty()) builder.baseUri(URI.create(registration.baseUri()));
        }
    }

    private static HostnameVerifier verifier(Class<?> api, String className) {
        try {
            return (HostnameVerifier) load(api, className).getDeclaredConstructor().newInstance();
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

    private static Class<?> load(Class<?> api, String name) {
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        for (ClassLoader loader : new ClassLoader[] {context, api.getClassLoader()}) {
            if (loader == null) continue;
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException next) {
                // try the next loader
            }
        }
        throw new ProcessingException("The class " + name + " named in the configuration of " + api.getName() + " was not found");
    }

    /** The MicroProfile Config lookups of one interface: the interface name first, then the config key. */
    private static final class Props {
        private final String[] prefixes;

        Props(Class<?> api) {
            RegisterRestClient registration = api.getAnnotation(RegisterRestClient.class);
            String key = registration == null ? "" : registration.configKey();
            // The specification gives the fully qualified interface name precedence over the config key.
            this.prefixes = key.isEmpty() ? new String[] {api.getName()} : new String[] {api.getName(), key};
        }

        Optional<String> raw(String suffix) {
            for (String prefix : prefixes) {
                Optional<String> value = ConfigAccess.value(prefix + "/mp-rest/" + suffix);
                if (value.isPresent()) return value;
            }
            return Optional.empty();
        }

        Optional<String> value(String suffix) {
            return raw(suffix);
        }
    }
}
