// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

/**
 * Lets a container integration take over the {@code @RestClient} injection of the client interfaces. By default
 * {@link MicroProfileRestClientModule} binds each interface itself, with Guice only. A container that supplies those
 * clients as its own beans, such as the Guiced CDI bridge with its synthetic beans, implements this service and
 * answers true so that the same keys are not bound twice. The client engine, {@link RestClientFactory}, is the same
 * either way.
 */
public interface ClientInjectionProvider {
    /**
     * @return true when the container supplies the {@code @RestClient} beans of this deployment
     */
    boolean providesInjection();
}
