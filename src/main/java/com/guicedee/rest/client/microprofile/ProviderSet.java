// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.core.Configuration;
import jakarta.ws.rs.core.Feature;
import jakarta.ws.rs.core.FeatureContext;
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
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The providers of one built client, instantiated and sorted once. Nothing here changes after construction, so a
 * request only iterates arrays.
 */
final class ProviderSet {
    private record Entry<T>(T provider, int priority, int order) {}

    final ClientRequestFilter[] requestFilters;
    final ClientResponseFilter[] responseFilters;
    final ReaderInterceptor[] readerInterceptors;
    final WriterInterceptor[] writerInterceptors;
    final MessageBodyReader<?>[] readers;
    final MessageBodyWriter<?>[] writers;
    final ParamConverterProvider[] converters;
    final ContextResolver<?>[] resolvers;
    final ResponseExceptionMapper<?>[] mappers;
    final AsyncInvocationInterceptorFactory[] asyncFactories;
    final ClientHeadersFactory headersFactory;

    private ProviderSet(Registrations registrations, boolean defaultMapper) {
        List<Entry<ClientRequestFilter>> requests = new ArrayList<>();
        List<Entry<ClientResponseFilter>> responses = new ArrayList<>();
        List<Entry<ReaderInterceptor>> readInterceptors = new ArrayList<>();
        List<Entry<WriterInterceptor>> writeInterceptors = new ArrayList<>();
        List<Entry<MessageBodyReader<?>>> bodyReaders = new ArrayList<>();
        List<Entry<MessageBodyWriter<?>>> bodyWriters = new ArrayList<>();
        List<Entry<ParamConverterProvider>> paramConverters = new ArrayList<>();
        List<Entry<ContextResolver<?>>> contextResolvers = new ArrayList<>();
        List<Entry<ResponseExceptionMapper<?>>> exceptionMappers = new ArrayList<>();
        List<Entry<AsyncInvocationInterceptorFactory>> async = new ArrayList<>();
        ClientHeadersFactory factory = null;

        Map<Registrations.Registration, Object> instances = new IdentityHashMap<>();
        int order = 0;
        for (Registrations.Registration registration : registrations.registrations()) {
            Object provider = registration.instance != null ? registration.instance
                    : instances.computeIfAbsent(registration, r -> ProviderInstantiators.instantiate(r.type));
            for (Map.Entry<Class<?>, Integer> contract : registration.contracts.entrySet()) {
                Class<?> type = contract.getKey();
                int priority = contract.getValue();
                if (type == ResponseExceptionMapper.class && registration.defaulted) {
                    priority = ((ResponseExceptionMapper<?>) provider).getPriority();
                }
                order++;
                if (type == ClientRequestFilter.class) requests.add(new Entry<>((ClientRequestFilter) provider, priority, order));
                else if (type == ClientResponseFilter.class) responses.add(new Entry<>((ClientResponseFilter) provider, priority, order));
                else if (type == ReaderInterceptor.class) readInterceptors.add(new Entry<>((ReaderInterceptor) provider, priority, order));
                else if (type == WriterInterceptor.class) writeInterceptors.add(new Entry<>((WriterInterceptor) provider, priority, order));
                else if (type == MessageBodyReader.class) bodyReaders.add(new Entry<>((MessageBodyReader<?>) provider, priority, order));
                else if (type == MessageBodyWriter.class) bodyWriters.add(new Entry<>((MessageBodyWriter<?>) provider, priority, order));
                else if (type == ParamConverterProvider.class) paramConverters.add(new Entry<>((ParamConverterProvider) provider, priority, order));
                else if (type == ContextResolver.class) contextResolvers.add(new Entry<>((ContextResolver<?>) provider, priority, order));
                else if (type == ResponseExceptionMapper.class) exceptionMappers.add(new Entry<>((ResponseExceptionMapper<?>) provider, priority, order));
                else if (type == AsyncInvocationInterceptorFactory.class) async.add(new Entry<>((AsyncInvocationInterceptorFactory) provider, priority, order));
                else if (type == ClientHeadersFactory.class) factory = (ClientHeadersFactory) provider;
            }
        }
        if (defaultMapper) {
            exceptionMappers.add(new Entry<>(DefaultResponseExceptionMapper.INSTANCE,
                    DefaultResponseExceptionMapper.INSTANCE.getPriority(), Integer.MAX_VALUE));
        }
        requestFilters = sorted(requests, ClientRequestFilter.class, false);
        responseFilters = sorted(responses, ClientResponseFilter.class, true);
        readerInterceptors = sorted(readInterceptors, ReaderInterceptor.class, false);
        writerInterceptors = sorted(writeInterceptors, WriterInterceptor.class, false);
        readers = sorted(bodyReaders, MessageBodyReader.class, false);
        writers = sorted(bodyWriters, MessageBodyWriter.class, false);
        converters = sorted(paramConverters, ParamConverterProvider.class, false);
        resolvers = sorted(contextResolvers, ContextResolver.class, false);
        mappers = sorted(exceptionMappers, ResponseExceptionMapper.class, false);
        asyncFactories = sorted(async, AsyncInvocationInterceptorFactory.class, false);
        headersFactory = factory;
    }

    @SuppressWarnings("unchecked")
    private static <T> T[] sorted(List<Entry<T>> entries, Class<?> type, boolean descending) {
        Comparator<Entry<T>> byPriority = Comparator.comparingInt(Entry::priority);
        Comparator<Entry<T>> comparator = descending
                ? byPriority.reversed().thenComparingInt(Entry::order)
                : byPriority.thenComparingInt(Entry::order);
        entries.sort(comparator);
        T[] result = (T[]) java.lang.reflect.Array.newInstance(type, entries.size());
        for (int i = 0; i < result.length; i++) result[i] = entries.get(i).provider();
        return result;
    }

    /** Runs the registered features, which may register more providers, then resolves the providers. */
    static ProviderSet resolve(Registrations registrations, boolean defaultMapper) {
        List<Registrations.Registration> features = new ArrayList<>();
        for (Registrations.Registration registration : registrations.registrations()) {
            if (registration.contracts.containsKey(Feature.class)) features.add(registration);
        }
        if (!features.isEmpty()) {
            FeatureContext context = new FeatureContextImpl(registrations);
            for (Registrations.Registration registration : features) {
                Feature feature = (Feature) (registration.instance != null ? registration.instance
                        : ProviderInstantiators.instantiate(registration.type));
                feature.configure(context);
            }
        }
        return new ProviderSet(registrations, defaultMapper);
    }

    /** The context a feature sees: its registrations land on the builder's registrations. */
    private static final class FeatureContextImpl implements FeatureContext {
        private final Registrations registrations;

        FeatureContextImpl(Registrations registrations) {
            this.registrations = registrations;
        }

        @Override public Configuration getConfiguration() { return registrations; }
        @Override public FeatureContext property(String name, Object value) { registrations.setProperty(name, value); return this; }
        @Override public FeatureContext register(Class<?> type) { registrations.register(type, null, null, null, null); return this; }
        @Override public FeatureContext register(Class<?> type, int priority) { registrations.register(type, null, priority, null, null); return this; }
        @Override public FeatureContext register(Class<?> type, Class<?>... contracts) { registrations.register(type, null, null, contracts, null); return this; }
        @Override public FeatureContext register(Class<?> type, Map<Class<?>, Integer> contracts) { registrations.register(type, null, null, null, contracts); return this; }
        @Override public FeatureContext register(Object instance) { registrations.register(instance.getClass(), instance, null, null, null); return this; }
        @Override public FeatureContext register(Object instance, int priority) { registrations.register(instance.getClass(), instance, priority, null, null); return this; }
        @Override public FeatureContext register(Object instance, Class<?>... contracts) { registrations.register(instance.getClass(), instance, null, contracts, null); return this; }
        @Override public FeatureContext register(Object instance, Map<Class<?>, Integer> contracts) { registrations.register(instance.getClass(), instance, null, null, contracts); return this; }
    }
}
