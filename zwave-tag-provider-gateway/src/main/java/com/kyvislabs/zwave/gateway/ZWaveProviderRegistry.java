package com.kyvislabs.zwave.gateway;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** The running Z-Wave JS providers by name, so {@code system.zwave.*} can reach them. */
final class ZWaveProviderRegistry {

    private static final ConcurrentHashMap<String, ZWaveTagProvider> PROVIDERS = new ConcurrentHashMap<>();

    private ZWaveProviderRegistry() {
    }

    static void register(String name, ZWaveTagProvider provider) {
        PROVIDERS.put(name, provider);
    }

    /** Removes the entry only if it is still this provider (a restart registers the new one first). */
    static void unregister(String name, ZWaveTagProvider provider) {
        PROVIDERS.remove(name, provider);
    }

    static List<ZWaveTagProvider> all() {
        return List.copyOf(PROVIDERS.values());
    }

    static List<String> names() {
        return PROVIDERS.keySet().stream().sorted().toList();
    }

    /** @throws IllegalArgumentException naming the running providers, since the usual cause is a typo. */
    static ZWaveTagProvider require(String name) {
        ZWaveTagProvider p = name == null ? null : PROVIDERS.get(name);
        if (p == null) {
            throw new IllegalArgumentException("No Z-Wave JS tag provider named '" + name
                    + "'. Running providers: " + names());
        }
        return p;
    }
}
