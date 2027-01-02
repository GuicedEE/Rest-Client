// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.google.inject.AbstractModule;
import com.google.inject.Key;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.utils.Discovery;
import org.eclipse.microprofile.rest.client.RestClientDefinitionException;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.eclipse.microprofile.rest.client.inject.RestClient;

import java.lang.annotation.Annotation;
import java.util.ServiceLoader;

/**
 * Binds {@code @RestClient}-qualified injection of every interface annotated with {@code @RegisterRestClient}. Each
 * binding creates the client with {@link RestClientFactory}, in the scope named by the interface's {@code scope}
 * property, which is dependent scope by default, as the specification defines. A scope annotation is bound by Guice, so the CDI module supplies the
 * CDI scopes; this module itself uses only Guice and the MicroProfile REST Client API. A container integration can
 * supply the clients as its own beans instead, see {@link ClientInjectionProvider}, in which case nothing is bound here.
 * An interface in a CDI normal scope without the CDI module fails the start-up with a message that names the interface,
 * the scope and the module.
 */
public final class MicroProfileRestClientModule extends AbstractModule implements IGuiceModule<MicroProfileRestClientModule> {
    @Override
    protected void configure() {
        // A container that supplies the clients as its own beans has to be the only binding of their keys
        for (var container : ServiceLoader.load(ClientInjectionProvider.class))
            if (container.providesInjection()) return;
        for (Class<?> type : Discovery.annotatedClasses(RegisterRestClient.class)) {
            if (type.isInterface()) bindClient(type);
        }
    }

    private <T> void bindClient(Class<T> api) {
        Class<? extends Annotation> scope;
        try {
            scope = RestClientFactory.scope(api);
        } catch (RestClientDefinitionException unsupported) {
            // Reported as it is, so the start-up fails naming the interface, the scope and the module that provides it
            addError(unsupported.getMessage());
            return;
        }
        var binding = bind(Key.get(api, RestClient.class)).toProvider(() -> RestClientFactory.create(api));
        if (scope != null) binding.in(scope);
    }
}
