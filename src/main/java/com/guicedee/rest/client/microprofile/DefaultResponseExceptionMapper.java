// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.ext.ResponseExceptionMapper;

/** The mapper a client has unless it is disabled: any status of 400 or more becomes a {@link WebApplicationException}. */
final class DefaultResponseExceptionMapper implements ResponseExceptionMapper<Throwable> {
    static final DefaultResponseExceptionMapper INSTANCE = new DefaultResponseExceptionMapper();

    private DefaultResponseExceptionMapper() {}

    @Override
    public Throwable toThrowable(Response response) {
        return new WebApplicationException("Unknown error, status code " + response.getStatus(), response);
    }

    @Override
    public boolean handles(int status, MultivaluedMap<String, Object> headers) {
        return status >= 400;
    }

    @Override
    public int getPriority() {
        return Priorities.USER;
    }
}
