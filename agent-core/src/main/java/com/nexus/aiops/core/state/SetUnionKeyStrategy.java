package com.nexus.aiops.core.state;

import com.alibaba.cloud.ai.graph.KeyStrategy;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Set-union reducer merging called tool fingerprints across parallel specialist branches.
 */
public class SetUnionKeyStrategy implements KeyStrategy {

    @Override
    public Object apply(Object oldValue, Object newValue) {
        Set<String> merged = new LinkedHashSet<>();
        addAll(merged, oldValue);
        addAll(merged, newValue);
        return merged;
    }

    private static void addAll(Set<String> target, Object source) {
        if (source instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    target.add(String.valueOf(item));
                }
            }
        } else if (source instanceof String s && !s.isBlank()) {
            target.add(s);
        }
    }
}
