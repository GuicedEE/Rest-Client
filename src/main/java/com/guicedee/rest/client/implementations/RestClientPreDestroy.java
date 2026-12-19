// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.implementations;

import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.rest.client.OAuth2TokenManager;
import lombok.extern.log4j.Log4j2;

/**
 * Releases everything the REST client keeps outside the injector when the context is destroyed: the discovered
 * endpoint definitions and resolved URLs, the cached {@code WebClient}s (bound to the Vert.x instance being
 * closed) and the cached OAuth2 tokens (issued for the destroyed generation's credentials).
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
        }
    }

    @Override
    public Integer sortOrder() {
        // Close clients before the Vert.x instance they run on is closed.
        return Integer.MIN_VALUE + 100;
    }
}
