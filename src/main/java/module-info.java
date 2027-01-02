// SPDX-License-Identifier: Apache-2.0
import com.google.inject.gee.InjectionPointProvider;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.client.services.lifecycle.IGuicePreStartup;
import com.guicedee.rest.client.RestClientConfigurator;
import com.guicedee.rest.client.implementations.RestClientBinder;
import com.guicedee.rest.client.implementations.RestClientInjectionPointProvision;
import com.guicedee.rest.client.implementations.RestClientPreStartup;

module com.guicedee.rest.client {
    exports com.guicedee.rest.client;
    exports com.guicedee.rest.client.annotations;
    exports com.guicedee.rest.client.implementations;
    exports com.guicedee.rest.client.microprofile;

    requires transitive com.guicedee.client;
    requires com.guicedee.telemetry;
    requires java.net.http;
    requires io.vertx.web.client;
    // web.client reads io.vertx.auth.common only through its static requires of oauth2; resolve it so
    // Bearer, Basic and OAuth2 request authentication links instead of failing with IllegalAccessError
    requires io.vertx.auth.oauth2;
    requires io.vertx.core;
    requires transitive com.guicedee.jsonrepresentation;
    requires transitive tools.jackson.databind;
    requires transitive tools.jackson.core;
    requires com.google.guice;
    requires io.github.classgraph;
    requires org.apache.logging.log4j.core;
    requires static lombok;
    requires io.smallrye.mutiny;
    requires io.vertx.web.common;
    requires jakarta.inject;
    requires com.guicedee.vertx;

    // MicroProfile REST Client engine: CDI free, optional pieces are linked only when present.
    // microprofile.rest.client.api is the named Guiced Services wrapper (com.guicedee.services:microprofile-rest-client-api).
    requires transitive microprofile.rest.client.api;
    requires transitive jakarta.ws.rs;
    requires jakarta.annotation;
    requires static io.smallrye.config.core;
    requires static jakarta.json;
    requires static jakarta.json.bind;
    requires static org.reactivestreams;

    opens com.guicedee.rest.client to
            com.google.guice,
            tools.jackson.databind;
    opens com.guicedee.rest.client.annotations to
            com.google.guice,
            tools.jackson.databind;
    opens com.guicedee.rest.client.implementations to
            com.google.guice,
            tools.jackson.databind;

    provides IGuiceModule with
            RestClientBinder,
            com.guicedee.rest.client.microprofile.MicroProfileRestClientModule;
    provides com.guicedee.client.services.lifecycle.IGuicePreDestroy with
            com.guicedee.rest.client.implementations.RestClientPreDestroy;
    provides IGuicePreStartup with
            RestClientPreStartup;
    provides InjectionPointProvider with
            RestClientInjectionPointProvision;

    provides com.google.inject.gee.BindingAnnotationProvider with
            com.guicedee.rest.client.microprofile.RestClientBindingAnnotations;
    provides org.eclipse.microprofile.rest.client.spi.RestClientBuilderResolver with
            com.guicedee.rest.client.microprofile.GuicedRestClientBuilderResolver;

    uses RestClientConfigurator;
    uses IGuiceModule;
    uses org.eclipse.microprofile.rest.client.spi.RestClientListener;
    uses com.guicedee.rest.client.microprofile.ProviderInstantiator;
    uses com.guicedee.rest.client.microprofile.ClientInjectionProvider;
}
