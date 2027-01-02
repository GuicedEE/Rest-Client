// SPDX-License-Identifier: Apache-2.0
open module com.guicedee.rest.client.test {
    requires transitive com.guicedee.rest.client;
    requires com.guicedee.guicedinjection;
    requires com.google.guice;
    requires io.vertx.core;
    requires org.junit.jupiter;
    requires jdk.httpserver;
    requires microprofile.rest.client.api;
    requires jakarta.ws.rs;
    requires jakarta.inject;
    requires com.guicedee.rest;
    requires io.smallrye.config.core;
    requires java.management;
    requires jdk.management;

    provides com.guicedee.rest.client.microprofile.ClientInjectionProvider with
            com.guicedee.rest.client.test.microprofile.ClientInjectionProviderTest.Container;

    exports com.guicedee.rest.client.test;
    exports com.guicedee.rest.client.test.classurls;
    exports com.guicedee.rest.client.test.microprofile;
}
