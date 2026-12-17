package com.nexus.aiops.core.state;

import com.alibaba.cloud.ai.graph.KeyStrategy;

/**
 * Thread-safe additive reducer for integer counters (globalStepCount, totalTokensUsed).
 */
public class SumKeyStrategy implements KeyStrategy {

    @Override
    public Object apply(Object oldValue, Object newValue) {
        int a = toInt(oldValue);
        int b = toInt(newValue);
        return a + b;
    }

    private static int toInt(Object val) {
        if (val instanceof Number n) {
            return n.intValue();
        }
        return 0;
    }
}
