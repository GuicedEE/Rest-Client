// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.google.inject.AbstractModule;
import com.google.inject.Key;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.utils.Discovery;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.eclipse.microprofile.rest.client.inject.RestClient;

import java.lang.annotation.Annotation;

/**
 * Binds {@code @RestClient}-qualified injection of every interface annotated with {@code @RegisterRestClient}. Each
 * binding creates the client with {@link RestClientFactory}, in the scope named by the interface's {@code scope}
 * property, which is dependent scope by default, as the specification defines. A scope annotation is bound by Guice, so the CDI module supplies the
 * CDI scopes; this module itself uses only Guice and the MicroProfile REST Client API.
 */
public final class MicroProfileRestClientModule extends AbstractModule implements IGuiceModule<MicroProfileRestClientModule> {
    @Override
    protected void configure() {
        for (Class<?> type : Discovery.annotatedClasses(RegisterRestClient.class)) {
            if (type.isInterface()) bindClient(type);
        }
    }

    private <T> void bindClient(Class<T> api) {
        var binding = bind(Key.get(api, RestClient.class)).toProvider(() -> RestClientFactory.create(api));
        Class<? extends Annotation> scope = RestClientFactory.scope(api);
        if (scope != null) binding.in(scope);
    }
}
