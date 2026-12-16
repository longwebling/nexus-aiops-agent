package com.nexus.aiops.target.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Controlled business thread pool ("order-fulfill-pool") instrumented with Micrometer
 * metrics and runtime resize/purge support for mcp-ops-server remediation.
 */
@Component
public class TargetThreadPoolConfig {

    public static final String POOL_NAME = "order-fulfill-pool";
    private static final int INITIAL_CORE = 4;
    private static final int INITIAL_MAX = 4;
    private static final int QUEUE_CAPACITY = 20;

    private final ThreadPoolExecutor executor;
    private final Counter rejectedCounter;

    public TargetThreadPoolConfig(MeterRegistry meterRegistry) {
        AtomicInteger threadIndex = new AtomicInteger(1);
        this.rejectedCounter = Counter.builder("nexus_thread_pool_rejected_total")
                .tag("pool", POOL_NAME)
                .register(meterRegistry);

        this.executor = new ThreadPoolExecutor(
                INITIAL_CORE,
                INITIAL_MAX,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, POOL_NAME + "-" + threadIndex.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                (r, e) -> {
                    rejectedCounter.increment();
                    throw new RejectedExecutionException(
                            "Task rejected from " + POOL_NAME + " [active=" + e.getActiveCount()
                                    + ", max=" + e.getMaximumPoolSize()
                                    + ", queued=" + e.getQueue().size() + "/" + QUEUE_CAPACITY + "]");
                }
        );

        Gauge.builder("nexus_thread_pool_active_threads", executor, ThreadPoolExecutor::getActiveCount)
                .tag("pool", POOL_NAME).register(meterRegistry);
        Gauge.builder("nexus_thread_pool_max_threads", executor, ThreadPoolExecutor::getMaximumPoolSize)
                .tag("pool", POOL_NAME).register(meterRegistry);
        Gauge.builder("nexus_thread_pool_queue_size", executor, e -> e.getQueue().size())
                .tag("pool", POOL_NAME).register(meterRegistry);
        Gauge.builder("nexus_thread_pool_queue_capacity", () -> QUEUE_CAPACITY)
                .tag("pool", POOL_NAME).register(meterRegistry);
    }

    public ThreadPoolExecutor getExecutor() {
        return executor;
    }

    public Map<String, Object> resetOrScale(int newMaxPoolSize, boolean purgeQueuedTasks) {
        int clamped = Math.max(4, Math.min(128, newMaxPoolSize));
        int oldMax = executor.getMaximumPoolSize();
        if (clamped >= executor.getCorePoolSize()) {
            executor.setMaximumPoolSize(clamped);
            executor.setCorePoolSize(Math.min(clamped, Math.max(INITIAL_CORE, clamped / 2)));
        } else {
            executor.setCorePoolSize(clamped);
            executor.setMaximumPoolSize(clamped);
        }

        int purged = 0;
        if (purgeQueuedTasks) {
            List<Runnable> drained = new ArrayList<>();
            executor.getQueue().drainTo(drained);
            purged = drained.size();
        }
        return Map.of(
                "poolName", POOL_NAME,
                "oldMaxSize", oldMax,
                "newMaxSize", executor.getMaximumPoolSize(),
                "purgedTaskCount", purged,
                "currentActiveCount", executor.getActiveCount()
        );
    }

    public void resetToInitial() {
        executor.getQueue().clear();
        executor.setCorePoolSize(INITIAL_CORE);
        executor.setMaximumPoolSize(INITIAL_MAX);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
