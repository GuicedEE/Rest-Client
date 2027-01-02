// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * A small least-recently-used cache for the heavy, shareable objects behind clients: TLS contexts and JDK HTTP clients.
 * It is bounded, so a program that keeps building clients with ever new material cannot grow it; an evicted entry is
 * not closed, because clients built from it may still be in use, so it is reclaimed once nothing refers to it.
 */
final class BoundedCache<K, V> {
    private final Map<K, V> entries;

    BoundedCache(int capacity) {
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > capacity;
            }
        };
    }

    /** The entry for the key, created with the function when there is none. The function must not use this cache. */
    synchronized V get(K key, Function<K, V> create) {
        V value = entries.get(key);
        if (value == null) {
            value = create.apply(key);
            entries.put(key, value);
        }
        return value;
    }

    synchronized void clear() {
        entries.clear();
    }

    synchronized int size() {
        return entries.size();
    }
}
