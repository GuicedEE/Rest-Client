// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.RuntimeType;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.MessageBodyReader;
import jakarta.ws.rs.ext.MessageBodyWriter;
import jakarta.ws.rs.ext.ParamConverterProvider;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.WriterInterceptor;
import org.eclipse.microprofile.rest.client.ext.AsyncInvocationInterceptorFactory;
import org.eclipse.microprofile.rest.client.ext.ClientHeadersFactory;
import org.eclipse.microprofile.rest.client.ext.ResponseExceptionMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The providers and properties registered on one builder. The builder owns the mutable instance; every built client
 * works from an immutable {@link ProviderSet} resolved once from it.
 */
final class Registrations implements Configuration {
    /** The contracts the client acts on. A provider implementing none of them is accepted and ignored. */
    static final List<Class<?>> CONTRACTS = List.of(
            ClientRequestFilter.class, ClientResponseFilter.class, MessageBodyReader.class, MessageBodyWriter.class,
            ReaderInterceptor.class, WriterInterceptor.class, ParamConverterProvider.class, ContextResolver.class,
            Feature.class, ResponseExceptionMapper.class, AsyncInvocationInterceptorFactory.class,
            ClientHeadersFactory.class);

    /** One registered provider class or instance. */
    static final class Registration {
        final Class<?> type;
        final Object instance;
        final Map<Class<?>, Integer> contracts;
        /** True when no priority was given, so an instance may still supply its own, as a mapper does. */
        final boolean defaulted;

        Registration(Class<?> type, Object instance, Map<Class<?>, Integer> contracts, boolean defaulted) {
            this.type = type;
            this.instance = instance;
            this.contracts = contracts;
            this.defaulted = defaulted;
        }
    }

    private final List<Registration> registrations = new ArrayList<>();
    private final Map<String, Object> properties = new LinkedHashMap<>();

    Registrations copy() {
        Registrations copy = new Registrations();
        copy.registrations.addAll(registrations);
        copy.properties.putAll(properties);
        return copy;
    }

    List<Registration> registrations() {
        return registrations;
    }

    void setProperty(String name, Object value) {
        if (value == null) properties.remove(name);
        else properties.put(name, value);
    }

    boolean containsType(Class<?> type) {
        for (Registration registration : registrations) {
            if (registration.type == type) return true;
        }
        return false;
    }

    void register(Class<?> type, Object instance, Integer priority, Class<?>[] requested,
                  Map<Class<?>, Integer> priorities) {
        if (type == null) throw new IllegalArgumentException("A provider is required");
        if (instance == null ? containsType(type) : isRegistered(instance)) return;
        if (instance != null && containsType(type)) return;
        Map<Class<?>, Integer> contracts = new LinkedHashMap<>();
        boolean defaulted = priority == null && priorities == null;
        Integer annotated = annotatedPriority(type);
        if (priorities != null) {
            for (Map.Entry<Class<?>, Integer> entry : priorities.entrySet()) {
                if (entry.getKey().isAssignableFrom(type)) contracts.put(entry.getKey(), entry.getValue());
            }
        } else {
            Class<?>[] selected = requested != null ? requested : implemented(type);
            for (Class<?> contract : selected) {
                if (!contract.isAssignableFrom(type)) continue;
                int value = priority != null ? priority : annotated != null ? annotated : Priorities.USER;
                contracts.put(contract, value);
            }
        }
        registrations.add(new Registration(type, instance, contracts, defaulted && annotated == null));
    }

    private static Class<?>[] implemented(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<>();
        for (Class<?> contract : CONTRACTS) {
            if (contract.isAssignableFrom(type)) found.add(contract);
        }
        return found.toArray(new Class<?>[0]);
    }

    static Integer annotatedPriority(Class<?> type) {
        Priority priority = type.getAnnotation(Priority.class);
        return priority == null ? null : priority.value();
    }

    @Override
    public RuntimeType getRuntimeType() {
        return RuntimeType.CLIENT;
    }

    @Override
    public Map<String, Object> getProperties() {
        return Collections.unmodifiableMap(properties);
    }

    @Override
    public Object getProperty(String name) {
        return properties.get(name);
    }

    @Override
    public java.util.Collection<String> getPropertyNames() {
        return Collections.unmodifiableSet(properties.keySet());
    }

    @Override
    public boolean isEnabled(Feature feature) {
        return feature != null && isRegistered(feature);
    }

    @Override
    public boolean isEnabled(Class<? extends Feature> featureClass) {
        return isRegistered(featureClass);
    }

    @Override
    public boolean isRegistered(Object component) {
        for (Registration registration : registrations) {
            if (registration.instance == component) return true;
        }
        return false;
    }

    @Override
    public boolean isRegistered(Class<?> componentClass) {
        for (Registration registration : registrations) {
            if (registration.type == componentClass) return true;
        }
        return false;
    }

    @Override
    public Map<Class<?>, Integer> getContracts(Class<?> componentClass) {
        for (Registration registration : registrations) {
            if (registration.type == componentClass) return Collections.unmodifiableMap(registration.contracts);
        }
        return Collections.emptyMap();
    }

    @Override
    public Set<Class<?>> getClasses() {
        Set<Class<?>> classes = new LinkedHashSet<>();
        for (Registration registration : registrations) {
            if (registration.instance == null) classes.add(registration.type);
        }
        return classes;
    }

    @Override
    public Set<Object> getInstances() {
        Set<Object> instances = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Registration registration : registrations) {
            if (registration.instance != null) instances.add(registration.instance);
        }
        return instances;
    }
}
