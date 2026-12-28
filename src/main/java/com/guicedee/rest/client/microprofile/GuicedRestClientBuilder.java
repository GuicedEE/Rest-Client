// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.core.Configuration;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;
import org.eclipse.microprofile.rest.client.ext.DefaultClientHeadersFactoryImpl;
import org.eclipse.microprofile.rest.client.ext.QueryParamStyle;
import org.eclipse.microprofile.rest.client.spi.RestClientListener;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * The MicroProfile REST Client builder of Guiced REST. It is CDI free: providers are instantiated through
 * {@link ProviderInstantiators}, which a CDI module may extend.
 */
public final class GuicedRestClientBuilder implements RestClientBuilder {
    /** MP Config / builder property that turns the default exception mapper off. */
    public static final String DISABLE_DEFAULT_MAPPER = "microprofile.rest.client.disable.default.mapper";

    private static volatile Executor defaultExecutor;

    private final Registrations registrations = new Registrations();
    private URI baseUri;
    private long connectTimeout;
    private long readTimeout;
    private Executor executor;
    private boolean followRedirects;
    private String proxyHost;
    private int proxyPort;
    private QueryParamStyle queryStyle = QueryParamStyle.MULTI_PAIRS;
    private SSLContext sslContext;
    private KeyStore trustStore;
    private KeyStore keyStore;
    private char[] keyPassword;
    private HostnameVerifier hostnameVerifier;
    private final HeaderMap<Object> headers = new HeaderMap<>();

    public GuicedRestClientBuilder() {
    }

    /** The executor asynchronous calls use when the builder is given none: one virtual thread per call. */
    static Executor defaultExecutor() {
        Executor value = defaultExecutor;
        if (value == null) {
            synchronized (GuicedRestClientBuilder.class) {
                value = defaultExecutor;
                if (value == null) {
                    defaultExecutor = value = java.util.concurrent.Executors.newThreadPerTaskExecutor(
                            Thread.ofVirtual().name("guiced-rest-client-", 0).factory());
                }
            }
        }
        return value;
    }

    // ---- RestClientBuilder -----------------------------------------------------------------------------------

    @Override
    public RestClientBuilder baseUrl(URL url) {
        if (url == null) throw new IllegalArgumentException("The base URL is null");
        try {
            this.baseUri = url.toURI();
        } catch (java.net.URISyntaxException failure) {
            throw new IllegalArgumentException(failure);
        }
        return this;
    }

    @Override
    public RestClientBuilder baseUri(URI uri) {
        if (uri == null) throw new IllegalArgumentException("The base URI is null");
        try {
            uri.toURL();
        } catch (MalformedURLException | IllegalArgumentException failure) {
            throw new IllegalArgumentException(failure);
        }
        this.baseUri = uri;
        return this;
    }

    @Override
    public RestClientBuilder connectTimeout(long timeout, TimeUnit unit) {
        if (timeout < 0) throw new IllegalArgumentException("The timeout is negative");
        this.connectTimeout = unit.toMillis(timeout);
        return this;
    }

    @Override
    public RestClientBuilder readTimeout(long timeout, TimeUnit unit) {
        if (timeout < 0) throw new IllegalArgumentException("The timeout is negative");
        this.readTimeout = unit.toMillis(timeout);
        return this;
    }

    @Override
    public RestClientBuilder executorService(ExecutorService executor) {
        if (executor == null) throw new IllegalArgumentException("The executor is null");
        this.executor = executor;
        return this;
    }

    @Override
    public RestClientBuilder sslContext(SSLContext sslContext) {
        this.sslContext = sslContext;
        return this;
    }

    @Override
    public RestClientBuilder trustStore(KeyStore trustStore) {
        this.trustStore = trustStore;
        return this;
    }

    @Override
    public RestClientBuilder keyStore(KeyStore keyStore, String keystorePassword) {
        this.keyStore = keyStore;
        this.keyPassword = keystorePassword == null ? null : keystorePassword.toCharArray();
        return this;
    }

    @Override
    public RestClientBuilder hostnameVerifier(HostnameVerifier hostnameVerifier) {
        this.hostnameVerifier = hostnameVerifier;
        return this;
    }

    @Override
    public RestClientBuilder followRedirects(boolean follow) {
        this.followRedirects = follow;
        return this;
    }

    @Override
    public RestClientBuilder proxyAddress(String proxyHost, int proxyPort) {
        if (proxyHost == null || proxyHost.isBlank() || proxyPort <= 0 || proxyPort > 65535) {
            throw new IllegalArgumentException("The proxy address " + proxyHost + ":" + proxyPort + " is invalid");
        }
        this.proxyHost = proxyHost;
        this.proxyPort = proxyPort;
        return this;
    }

    @Override
    public RestClientBuilder queryParamStyle(QueryParamStyle style) {
        if (style == null) throw new IllegalArgumentException("The query parameter style is null");
        this.queryStyle = style;
        return this;
    }

    @Override
    public RestClientBuilder header(String name, Object value) {
        if (name == null) throw new NullPointerException("The header name is null");
        if (value == null) throw new NullPointerException("The header value is null");
        headers.add(name, value);
        return this;
    }

    // ---- Configurable ----------------------------------------------------------------------------------------

    @Override
    public Configuration getConfiguration() {
        return registrations;
    }

    @Override
    public RestClientBuilder property(String name, Object value) {
        registrations.setProperty(name, value);
        return this;
    }

    @Override public RestClientBuilder register(Class<?> type) { registrations.register(type, null, null, null, null); return this; }
    @Override public RestClientBuilder register(Class<?> type, int priority) { registrations.register(type, null, priority, null, null); return this; }
    @Override public RestClientBuilder register(Class<?> type, Class<?>... contracts) { registrations.register(type, null, null, contracts, null); return this; }
    @Override public RestClientBuilder register(Class<?> type, Map<Class<?>, Integer> contracts) { registrations.register(type, null, null, null, contracts); return this; }
    @Override public RestClientBuilder register(Object instance) { registrations.register(instance.getClass(), instance, null, null, null); return this; }
    @Override public RestClientBuilder register(Object instance, int priority) { registrations.register(instance.getClass(), instance, priority, null, null); return this; }
    @Override public RestClientBuilder register(Object instance, Class<?>... contracts) { registrations.register(instance.getClass(), instance, null, contracts, null); return this; }
    @Override public RestClientBuilder register(Object instance, Map<Class<?>, Integer> contracts) { registrations.register(instance.getClass(), instance, null, null, contracts); return this; }

    // ---- build -----------------------------------------------------------------------------------------------

    @Override
    public <T> T build(Class<T> type) throws IllegalStateException, RestClientDefinitionException {
        if (type == null) throw new RestClientDefinitionException("The interface is null");
        if (baseUri == null) {
            throw new IllegalStateException("The base URI of the client is not set; call baseUri or baseUrl");
        }
        RestInterface model = RestInterface.of(type);
        validateSubresources(model, new java.util.HashSet<>());
        for (RestClientListener listener : ServiceLoader.load(RestClientListener.class)) {
            listener.onNewClient(type, this);
        }

        Registrations effective = registrations.copy();
        for (RestInterface.ProviderRef reference : model.providers) {
            if (effective.containsType(reference.type())) continue;
            if (reference.priority() >= 0) effective.register(reference.type(), null, reference.priority(), null, null);
            else effective.register(reference.type(), null, null, null, null);
        }
        if (model.headersFactoryDeclared && !hasHeadersFactory(effective)) {
            Class<?> factory = model.headersFactory == null ? DefaultClientHeadersFactoryImpl.class : model.headersFactory;
            effective.register(factory, null, null, new Class<?>[] {org.eclipse.microprofile.rest.client.ext.ClientHeadersFactory.class}, null);
        }
        boolean defaultMapper = !disabledDefaultMapper(effective);
        ProviderSet providers = ProviderSet.resolve(effective, defaultMapper);

        SSLContext context = Tls.context(sslContext, trustStore, keyStore, keyPassword);
        boolean verified = hostnameVerifier != null;
        if (verified) context = Tls.verifying(context, hostnameVerifier);
        HttpTransport transport = new HttpTransport(new HttpTransport.Settings(connectTimeout, readTimeout,
                followRedirects, proxyHost, proxyPort, context, verified));
        ClientEngine.Shared shared = new ClientEngine.Shared(baseUri, providers, effective, transport,
                executor != null ? executor : defaultExecutor(), queryStyle, headers);
        return new ClientEngine(shared, model, baseUri).newProxy();
    }

    private static boolean hasHeadersFactory(Registrations registrations) {
        for (Registrations.Registration registration : registrations.registrations()) {
            if (registration.contracts.containsKey(org.eclipse.microprofile.rest.client.ext.ClientHeadersFactory.class)) return true;
        }
        return false;
    }

    private static boolean disabledDefaultMapper(Registrations registrations) {
        Object property = registrations.getProperty(DISABLE_DEFAULT_MAPPER);
        if (property != null) return Boolean.parseBoolean(property.toString());
        return ConfigAccess.flag(DISABLE_DEFAULT_MAPPER);
    }

    /** Resolving every sub-resource interface now makes a faulty one fail the build, not the first call. */
    private static void validateSubresources(RestInterface model, java.util.Set<Class<?>> seen) {
        if (!seen.add(model.type)) return;
        List<RestInterface.RestMethod> methods = new ArrayList<>(List.of(model.ordered));
        for (RestInterface.RestMethod method : methods) {
            if (method.subresource != null) validateSubresources(RestInterface.of(method.subresource), seen);
        }
    }
}
