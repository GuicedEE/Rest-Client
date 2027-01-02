// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.implementations;

import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.rest.client.OAuth2TokenManager;
import lombok.extern.log4j.Log4j2;

/**
 * Releases everything the REST client keeps outside the injector when the context is destroyed: the discovered
 * endpoint definitions and resolved URLs, the cached {@code WebClient}s (bound to the Vert.x instance being
 * closed) and the cached OAuth2 tokens (issued for the destroyed generation's credentials), and what the MicroProfile clients resolved
 * once per interface.
 */
@Log4j2
public class RestClientPreDestroy implements IGuicePreDestroy<RestClientPreDestroy> {
    @Override
    public void onDestroy() {
        log.debug("RestClient pre-destroy: releasing clients, tokens and endpoint registry");
        try {
            RestClientBinder.closeWebClients();
        } finally {
            OAuth2TokenManager.clearCache();
            RestClientRegistry.reset();
            // the MicroProfile clients' settings and shared HTTP clients belong to the destroyed generation as well
            com.guicedee.rest.client.microprofile.RestClientFactory.reset();
        }
    }

    @Override
    public Integer sortOrder() {
        // Close clients before the Vert.x instance they run on is closed.
        return Integer.MIN_VALUE + 100;
    }
}
