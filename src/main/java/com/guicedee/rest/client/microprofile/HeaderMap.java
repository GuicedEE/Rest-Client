// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.RuntimeDelegate;
import jakarta.ws.rs.core.AbstractMultivaluedMap;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A multivalued map whose keys ignore case, the shape HTTP header names have. */
final class HeaderMap<V> extends AbstractMultivaluedMap<String, V> {
    HeaderMap() {
        super(new TreeMap<>(String.CASE_INSENSITIVE_ORDER));
    }

    /** The header value as it travels on the wire. */
    static String text(Object value) {
        if (value == null) return "";
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Date date) {
            return DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.ofInstant(date.toInstant(), ZoneOffset.UTC));
        }
        try {
            var delegate = RuntimeDelegate.getInstance().createHeaderDelegate((Class<Object>) value.getClass());
            if (delegate != null) return delegate.toString(value);
        } catch (RuntimeException | LinkageError unavailable) {
            // Fall through to toString().
        }
        return value.toString();
    }

    /** A copy with every value rendered as text. */
    static HeaderMap<String> texts(MultivaluedMap<String, ?> source) {
        HeaderMap<String> result = new HeaderMap<>();
        for (Map.Entry<String, ? extends List<?>> entry : source.entrySet()) {
            List<String> values = new ArrayList<>(entry.getValue().size());
            for (Object value : entry.getValue()) values.add(text(value));
            result.put(entry.getKey(), values);
        }
        return result;
    }

    /** A copy holding the values as given. */
    static <T> HeaderMap<Object> objects(MultivaluedMap<String, T> source) {
        HeaderMap<Object> result = new HeaderMap<>();
        for (Map.Entry<String, List<T>> entry : source.entrySet()) {
            result.put(entry.getKey(), new ArrayList<Object>(entry.getValue()));
        }
        return result;
    }

    /** The values joined into one header line. */
    static String join(List<?> values) {
        if (values == null || values.isEmpty()) return null;
        if (values.size() == 1) return text(values.get(0));
        StringBuilder joined = new StringBuilder();
        for (Object value : values) {
            if (!joined.isEmpty()) joined.append(',');
            joined.append(text(value));
        }
        return joined.toString();
    }
}
