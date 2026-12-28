// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

/**
 * Supplies the instances of providers that a client registers by class. Without an implementation a provider is
 * created through its public no-argument constructor, or by the Guiced injector once the Guiced context is running.
 * A container integration, such as CDI, implements this service to hand out the instances it manages. The first
 * implementation that returns an instance wins.
 */
public interface ProviderInstantiator {
    /**
     * @param type the registered provider class
     * @return the instance to use, or {@code null} to leave the class to the next instantiator
     */
    <T> T instantiate(Class<T> type);
}
