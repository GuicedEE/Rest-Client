// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.guicedee.client.IGuiceContext;
import jakarta.ws.rs.ProcessingException;

import java.lang.reflect.Constructor;
import java.util.ServiceLoader;

/** Creates provider instances, preferring a container's own instance over plain construction. */
final class ProviderInstantiators {
    private ProviderInstantiators() {}

    static <T> T instantiate(Class<T> type) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        ServiceLoader<ProviderInstantiator> services = loader == null
                ? ServiceLoader.load(ProviderInstantiator.class)
                : ServiceLoader.load(ProviderInstantiator.class, loader);
        for (ProviderInstantiator instantiator : services) {
            T instance = instantiator.instantiate(type);
            if (instance != null) return instance;
        }
        T injected = injected(type);
        if (injected != null) return injected;
        try {
            Constructor<T> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw new ProcessingException("Cannot create the provider " + type.getName(), failure);
        }
    }

    /** The Guiced injector supplies injectable providers once the context is running; never starts it. */
    private static <T> T injected(Class<T> type) {
        try {
            var injector = IGuiceContext.instance().existingInjector();
            return injector.isPresent() ? injector.get().getInstance(type) : null;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }
}
