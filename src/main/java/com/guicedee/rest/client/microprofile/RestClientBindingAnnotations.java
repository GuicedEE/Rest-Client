// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import com.google.inject.gee.BindingAnnotationProvider;
import jakarta.inject.Qualifier;

import java.lang.annotation.Annotation;
import java.util.List;

/**
 * Lets Guice take {@code @RestClient}, which is a JSR 330 qualifier, as a binding annotation when no CDI module supplies
 * the same rule, so that {@code @Inject @RestClient} works on a plain Guiced runtime.
 */
public final class RestClientBindingAnnotations implements BindingAnnotationProvider {
    @Override
    public List<Class<? extends Annotation>> getBindingAnnotations() {
        return List.of(Qualifier.class);
    }
}
