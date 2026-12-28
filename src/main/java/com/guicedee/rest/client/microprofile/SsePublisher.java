// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.sse.InboundSseEvent;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A server-sent-events call as a Reactive Streams publisher. Every subscription makes its own request and reads the
 * stream on its own thread, but hands events downstream only against demand, so a slow subscriber slows the read
 * instead of growing a buffer. Signals to one subscriber are serial and never recurse.
 */
final class SsePublisher implements Publisher<Object> {
    private static final int BUFFER = 256;
    private static final Object COMPLETE = new Object();

    private final ClientEngine engine;
    private final Object proxy;
    private final RestInterface.RestMethod method;
    private final Object[] arguments;

    private SsePublisher(ClientEngine engine, Object proxy, RestInterface.RestMethod method, Object[] arguments) {
        this.engine = engine;
        this.proxy = proxy;
        this.method = method;
        this.arguments = arguments;
    }

    static Object create(ClientEngine engine, Object proxy, RestInterface.RestMethod method, Object[] arguments) {
        return new SsePublisher(engine, proxy, method, arguments);
    }

    @Override
    public void subscribe(Subscriber<? super Object> subscriber) {
        if (subscriber == null) throw new NullPointerException("The subscriber is null");
        Flow flow = new Flow(subscriber);
        subscriber.onSubscribe(flow);
        engine.shared().executor.execute(flow::run);
    }

    private final class Flow implements Subscription {
        private final Subscriber<? super Object> subscriber;
        private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(BUFFER);
        private final AtomicLong demand = new AtomicLong();
        private final AtomicInteger work = new AtomicInteger();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile Throwable failure;
        private volatile boolean finished;
        private volatile ClientResponse response;
        private boolean terminated;

        Flow(Subscriber<? super Object> subscriber) {
            this.subscriber = subscriber;
        }

        @Override
        public void request(long n) {
            if (n <= 0) {
                cancel();
                failure = new IllegalArgumentException("Rule 3.9: the demand must be positive, but was " + n);
                finished = true;
                signalTerminal();
                return;
            }
            demand.accumulateAndGet(n, (current, add) -> {
                long sum = current + add;
                return sum < 0 ? Long.MAX_VALUE : sum;
            });
            drain();
        }

        @Override
        public void cancel() {
            if (!cancelled.compareAndSet(false, true)) return;
            ClientResponse open = response;
            if (open != null) open.close();
            queue.clear();
        }

        /** Runs on the subscription's own thread: send the request, then read events until the stream ends. */
        void run() {
            try {
                ClientResponse reply = engine.exchange(proxy, method, arguments);
                response = reply;
                if (cancelled.get()) {
                    reply.close();
                    return;
                }
                InputStream stream = reply.rawStream();
                if (stream == null) {
                    finish(null);
                    return;
                }
                MediaType type = MediaType.APPLICATION_JSON_TYPE;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    Event event = new Event(reply, engine.shared().entities);
                    String line;
                    while (!cancelled.get() && (line = reader.readLine()) != null) {
                        if (line.isEmpty()) {
                            if (!event.isEmpty()) {
                                if (!offer(convert(event))) return;
                                event = new Event(reply, engine.shared().entities);
                            }
                        } else {
                            event.field(line);
                        }
                    }
                    if (!cancelled.get() && !event.isEmpty()) offer(convert(event));
                }
                finish(null);
            } catch (Throwable thrown) {
                if (!cancelled.get()) finish(thrown);
            }
        }

        private Object convert(Event event) {
            Class<?> raw = method.resultRaw;
            if (raw == InboundSseEvent.class || raw == Object.class) return event;
            if (!event.hasData()) return null;
            if (raw == String.class) return event.data();
            return event.readData(raw, method.resultType, MediaType.APPLICATION_JSON_TYPE);
        }

        private boolean offer(Object item) throws InterruptedException {
            if (item == null) return true;
            while (!cancelled.get()) {
                if (queue.offer(item, 100, TimeUnit.MILLISECONDS)) {
                    drain();
                    return true;
                }
            }
            return false;
        }

        private void finish(Throwable thrown) {
            failure = thrown;
            finished = true;
            drain();
            ClientResponse open = response;
            if (open != null) open.close();
        }

        private void signalTerminal() {
            drain();
        }

        private void drain() {
            if (work.getAndIncrement() != 0) return;
            int missed = 1;
            do {
                if (cancelled.get() && failure == null) {
                    queue.clear();
                } else {
                    while (!terminated && demand.get() > 0 && !(cancelled.get() && failure == null)) {
                        Object next = queue.poll();
                        if (next == null) break;
                        if (demand.get() != Long.MAX_VALUE) demand.decrementAndGet();
                        subscriber.onNext(next);
                    }
                    if (!terminated && finished && (queue.isEmpty() || failure != null && cancelled.get())) {
                        terminated = true;
                        if (failure != null) subscriber.onError(failure);
                        else subscriber.onComplete();
                    }
                }
                missed = work.addAndGet(-missed);
            } while (missed != 0);
        }
    }

    /** One parsed event of the stream. */
    private static final class Event implements InboundSseEvent {
        private final ClientResponse response;
        private final Entities entities;
        private String id;
        private String name;
        private StringBuilder comment;
        private StringBuilder data;
        private long retry = -1;
        private boolean any;

        Event(ClientResponse response, Entities entities) {
            this.response = response;
            this.entities = entities;
        }

        void field(String line) {
            any = true;
            if (line.charAt(0) == ':') {
                String text = line.substring(1);
                if (text.startsWith(" ")) text = text.substring(1);
                if (comment == null) comment = new StringBuilder(text);
                else comment.append('\n').append(text);
                return;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) value = value.substring(1);
            switch (field) {
                case "id" -> id = value;
                case "event" -> name = value;
                case "data" -> {
                    if (data == null) data = new StringBuilder(value);
                    else data.append('\n').append(value);
                }
                case "retry" -> {
                    try {
                        retry = Long.parseLong(value.trim());
                    } catch (NumberFormatException ignored) {
                        // An invalid retry is ignored, as the SSE specification says.
                    }
                }
                default -> {
                    // Unknown fields are ignored.
                }
            }
        }

        boolean hasData() {
            return data != null;
        }

        String data() {
            return data == null ? null : data.toString();
        }

        @Override public String getId() { return id; }
        @Override public String getName() { return name; }
        @Override public String getComment() { return comment == null ? null : comment.toString(); }
        @Override public long getReconnectDelay() { return retry; }
        @Override public boolean isReconnectDelaySet() { return retry >= 0; }
        @Override public boolean isEmpty() { return !any; }
        @Override public String readData() { return data(); }
        @Override public <T> T readData(Class<T> type) { return readData(type, MediaType.TEXT_PLAIN_TYPE); }
        @Override public <T> T readData(GenericType<T> type) { return readData(type, MediaType.TEXT_PLAIN_TYPE); }

        @SuppressWarnings("unchecked")
        @Override
        public <T> T readData(Class<T> type, MediaType mediaType) {
            return (T) readData(type, type, mediaType);
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> T readData(GenericType<T> type, MediaType mediaType) {
            return (T) readData(type.getRawType(), type.getType(), mediaType);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        Object readData(Class<?> raw, Type generic, MediaType mediaType) {
            if (data == null) return null;
            if (raw == String.class) return data();
            try {
                InputStream input = new ByteArrayInputStream(data().getBytes(StandardCharsets.UTF_8));
                return entities.read(input, mediaType, response.textHeaders(), (Class) raw, generic,
                        new java.lang.annotation.Annotation[0], new java.util.HashMap<>());
            } catch (IOException failure) {
                throw new jakarta.ws.rs.ProcessingException(failure);
            }
        }
    }
}
