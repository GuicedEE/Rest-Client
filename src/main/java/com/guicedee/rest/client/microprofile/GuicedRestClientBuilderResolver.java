// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.eclipse.microprofile.rest.client.spi.RestClientBuilderResolver;

/** Makes {@link GuicedRestClientBuilder} the builder behind {@code RestClientBuilder.newBuilder()}. */
public final class GuicedRestClientBuilderResolver extends RestClientBuilderResolver {
    public GuicedRestClientBuilderResolver() {
    }

    @Override
    public RestClientBuilder newBuilder() {
        return new GuicedRestClientBuilder();
    }
}
