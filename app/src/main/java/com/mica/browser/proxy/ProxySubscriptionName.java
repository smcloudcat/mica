package com.mica.browser.proxy;

import java.util.HashSet;
import java.util.Set;
import java.util.function.LongFunction;

/** Allocates display names safely across overlapping subscription imports. */
public final class ProxySubscriptionName {
    public static final class Allocator {
        private long nextOrdinal = 1;

        public synchronized String reserve(long firstOrdinal, Iterable<String> existingNames,
                LongFunction<String> nameForOrdinal) {
            if (firstOrdinal < 1 || nameForOrdinal == null) {
                throw new IllegalArgumentException("invalid subscription name request");
            }
            Set<String> used = new HashSet<>();
            if (existingNames != null) {
                for (String name : existingNames) if (name != null) used.add(name);
            }
            long ordinal = Math.max(firstOrdinal, nextOrdinal);
            while (ordinal < Long.MAX_VALUE) {
                String candidate = nameForOrdinal.apply(ordinal);
                if (candidate == null || candidate.trim().isEmpty()) {
                    throw new IllegalArgumentException("generated subscription name is empty");
                }
                nextOrdinal = ordinal + 1;
                if (!used.contains(candidate)) return candidate;
                ordinal++;
            }
            throw new IllegalStateException("No available subscription name");
        }
    }

    private static final Allocator PROCESS = new Allocator();

    private ProxySubscriptionName() {}

    public static String reserve(long firstOrdinal, Iterable<String> existingNames,
            LongFunction<String> nameForOrdinal) {
        return PROCESS.reserve(firstOrdinal, existingNames, nameForOrdinal);
    }
}
