// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import java.util.Optional;

/**
 * MicroProfile Config, when it is present. A client works without it; every lookup answers empty when the API or a
 * configuration is not available.
 */
final class ConfigAccess {
    private static final boolean PRESENT = present();

    private ConfigAccess() {
    }

    private static boolean present() {
        try {
            Class.forName("org.eclipse.microprofile.config.ConfigProvider", false, ConfigAccess.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    static Optional<String> value(String name) {
        if (!PRESENT) return Optional.empty();
        try {
            return Impl.value(name);
        } catch (RuntimeException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    static boolean flag(String name) {
        return value(name).map(Boolean::parseBoolean).orElse(false);
    }

    /**
     * Identifies the configuration the lookups are answered from: the same object for as long as the context class
     * loader's configuration is the same one, so settings resolved from it stay valid, and another one when the
     * configuration is released or replaced.
     */
    static Object source() {
        if (!PRESENT) return ABSENT;
        try {
            return Impl.config();
        } catch (RuntimeException | LinkageError unavailable) {
            return ABSENT;
        }
    }

    private static final Object ABSENT = new Object();

    /** Keeps the MP Config types out of this class's own linkage. */
    private static final class Impl {
        static Object config() {
            return org.eclipse.microprofile.config.ConfigProvider.getConfig();
        }

        static Optional<String> value(String name) {
            return org.eclipse.microprofile.config.ConfigProvider.getConfig().getOptionalValue(name, String.class);
        }
    }
}
