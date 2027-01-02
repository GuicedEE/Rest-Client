// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.guicedee.client.services.lifecycle.IGuiceModule;
import jakarta.ws.rs.ProcessingException;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;

import java.lang.annotation.Annotation;
import java.util.Optional;
import java.util.ServiceLoader;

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
    private static final String CDI_MODULE = "com.guicedee.cdi.GuiceCDIModule";

    private RestClientFactory() {
    }

    /**
     * Builds a client with the interface's annotation and configuration applied. The configuration is read once for the
     * interface, see {@link RestClientSettings}, not again for every client built.
     */
    public static <T> T create(Class<T> api) {
        RestClientBuilder builder = RestClientBuilder.newBuilder();
        RestClientSettings.of(api).apply(builder, api);
        return builder.build(api);
    }

    /**
     * Forgets everything kept for the clients built so far: the settings read per interface, the TLS contexts and the
     * HTTP clients shared between clients. A container calls it when its context is destroyed; the next client is built
     * from configuration read again. Clients already built keep working.
     */
    public static void reset() {
        RestClientSettings.clear();
        Tls.clear();
        HttpTransport.clear();
    }

    /**
     * The scope annotation class for a client interface: the {@code scope} property when set, otherwise a scope
     * annotation on the interface itself, otherwise null, which is the default, dependent scope: every injection gets
     * its own client.
     */
    public static Class<? extends Annotation> scope(Class<?> api) {
        Optional<String> name = new RestClientSettings.Props(api).value("scope").map(String::trim);
        if (name.isPresent()) {
            if (DEPENDENT.equals(name.get())) return null;
            return supported(api, load(api, name.get()).asSubclass(Annotation.class), "the scope property");
        }
        for (Annotation annotation : api.getAnnotations()) {
            Class<? extends Annotation> type = annotation.annotationType();
            if (DEPENDENT.equals(type.getName())) return null;
            if (isScope(type)) return supported(api, type, "the interface");
        }
        return null;
    }

    /**
     * A CDI normal scope is bound by the CDI module; without it Guice would fail the start-up with "No scope is bound to
     * ApplicationScoped", which names neither the interface nor the module that is missing.
     */
    private static Class<? extends Annotation> supported(Class<?> api, Class<? extends Annotation> scope, String declaredBy) {
        if (isNormalScope(scope) && !cdiModulePresent()) {
            throw new RestClientDefinitionException("The REST client interface " + api.getName() + " is in the scope "
                    + scope.getName() + ", declared by " + declaredBy + ", which is a CDI normal scope. Guiced binds the"
                    + " CDI scopes with the CDI module (com.guicedee:cdi, module com.guicedee.cdi), which is not part of this"
                    + " application. Add the CDI module, or use jakarta.inject.Singleton, or leave the interface in the default"
                    + " dependent scope.");
        }
        return scope;
    }

    private static boolean isNormalScope(Class<? extends Annotation> type) {
        for (Annotation meta : type.getAnnotations()) {
            if ("jakarta.enterprise.context.NormalScope".equals(meta.annotationType().getName())) return true;
        }
        return false;
    }

    /** The CDI module registers itself as a Guice module; it is looked for by name, so nothing links to it. */
    private static boolean cdiModulePresent() {
        return ServiceLoader.load(IGuiceModule.class).stream()
                .anyMatch(provider -> CDI_MODULE.equals(provider.type().getName()));
    }

    /** A scope annotation is a JSR 330 scope or a CDI normal scope; the CDI one is recognised by name, not linked. */
    private static boolean isScope(Class<? extends Annotation> type) {
        for (Annotation meta : type.getAnnotations()) {
            String name = meta.annotationType().getName();
            if ("jakarta.inject.Scope".equals(name) || "jakarta.enterprise.context.NormalScope".equals(name)) return true;
        }
        return false;
    }

    static Class<?> load(Class<?> api, String name) {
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
}
