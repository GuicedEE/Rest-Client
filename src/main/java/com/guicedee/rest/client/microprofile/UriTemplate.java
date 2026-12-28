// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * A path template parsed once into literal parts and variables, so that building a request path is a single pass over
 * arrays. Variables are written {@code {name}} or {@code {name: regex}}; the expression is ignored on a client.
 */
final class UriTemplate {
    private final String[] literals;
    private final String[] variables;
    private final Set<String> names;

    private UriTemplate(String[] literals, String[] variables) {
        this.literals = literals;
        this.variables = variables;
        this.names = new LinkedHashSet<>(List.of(variables));
    }

    static UriTemplate parse(String template) {
        List<String> literals = new ArrayList<>();
        List<String> variables = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        int depth = 0;
        StringBuilder variable = null;
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (variable == null) {
                if (c == '{') {
                    variable = new StringBuilder();
                    depth = 1;
                } else {
                    literal.append(c);
                }
            } else if (c == '{') {
                depth++;
                variable.append(c);
            } else if (c == '}' && --depth == 0) {
                String expression = variable.toString();
                int colon = expression.indexOf(':');
                variables.add((colon < 0 ? expression : expression.substring(0, colon)).trim());
                literals.add(literal.toString());
                literal.setLength(0);
                variable = null;
            } else {
                variable.append(c);
            }
        }
        if (variable != null) throw new IllegalArgumentException("Unbalanced braces in the path template " + template);
        literals.add(literal.toString());
        return new UriTemplate(literals.toArray(new String[0]), variables.toArray(new String[0]));
    }

    Set<String> names() {
        return names;
    }

    boolean isLiteral() {
        return variables.length == 0;
    }

    String expand(Function<String, String> values) {
        if (variables.length == 0) return literals[0];
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < variables.length; i++) {
            path.append(literals[i]);
            String value = values.apply(variables[i]);
            if (value == null) {
                throw new IllegalArgumentException("No value for the path parameter " + variables[i]);
            }
            path.append(encodeSegment(value));
        }
        return path.append(literals[variables.length]).toString();
    }

    /** Joins two path parts with exactly one slash; an empty part or a lone slash adds nothing. */
    static String join(String left, String right) {
        if (right == null || right.isEmpty() || right.equals("/")) return left == null ? "" : left;
        if (left == null || left.isEmpty()) return right.startsWith("/") ? right : "/" + right;
        boolean leftSlash = left.endsWith("/");
        boolean rightSlash = right.startsWith("/");
        if (leftSlash && rightSlash) return left + right.substring(1);
        if (!leftSlash && !rightSlash) return left + "/" + right;
        return left + right;
    }

    private static final String SEGMENT_SAFE = "!$&'()*+,;=:@";
    private static final String QUERY_SAFE = "!$'()*,;:@/?[]";

    static String encodeSegment(String value) {
        return encode(value, SEGMENT_SAFE);
    }

    static String encodeQuery(String value) {
        return encode(value, QUERY_SAFE);
    }

    private static String encode(String value, String safe) {
        StringBuilder encoded = null;
        byte[] bytes = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean plain = c < 128 && (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || c == '-' || c == '.' || c == '_' || c == '~' || safe.indexOf(c) >= 0);
            if (plain) {
                if (encoded != null) encoded.append(c);
                continue;
            }
            if (encoded == null) {
                encoded = new StringBuilder(value.length() + 16).append(value, 0, i);
            }
            int length = Character.isHighSurrogate(c) && i + 1 < value.length() ? 2 : 1;
            bytes = value.substring(i, i + length).getBytes(StandardCharsets.UTF_8);
            for (byte b : bytes) {
                encoded.append('%').append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xF, 16)))
                        .append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
            }
            i += length - 1;
        }
        return encoded == null ? value : encoded.toString();
    }
}
