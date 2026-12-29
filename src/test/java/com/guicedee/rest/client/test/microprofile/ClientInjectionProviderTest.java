// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.test.microprofile;

import com.google.inject.Guice;
import com.google.inject.Key;
import com.guicedee.rest.client.microprofile.ClientInjectionProvider;
import com.guicedee.rest.client.microprofile.MicroProfileRestClientModule;
import jakarta.ws.rs.GET;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A container that supplies the clients as its own beans is the only one to bind their {@code @RestClient} keys. */
class ClientInjectionProviderTest {
    /** Registered as a service in this test module; answers as the test says. */
    public static final class Container implements ClientInjectionProvider {
        static volatile boolean supplies;

        @Override
        public boolean providesInjection() {
            return supplies;
        }
    }

    @RegisterRestClient(baseUri = "http://127.0.0.1:1")
    public interface Owned {
        @GET
        String get();
    }

    @AfterEach
    void reset() {
        Container.supplies = false;
    }

    @Test
    void theModuleBindsTheKeysByDefault() {
        var injector = Guice.createInjector(new MicroProfileRestClientModule());
        assertNotNull(injector.getExistingBinding(Key.get(Owned.class, RestClient.class)));
    }

    @Test
    void theModuleBindsNothingWhenAContainerSuppliesTheClients() {
        Container.supplies = true;
        var injector = Guice.createInjector(new MicroProfileRestClientModule());
        assertNull(injector.getExistingBinding(Key.get(Owned.class, RestClient.class)));
    }
}
