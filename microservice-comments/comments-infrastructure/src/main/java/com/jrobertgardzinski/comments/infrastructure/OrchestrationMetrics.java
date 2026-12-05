package com.jrobertgardzinski.comments.infrastructure;

import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Every run of every scenario, in one place: a timer on the metrics endpoint, tagged with the
 * scenario's name, kind and result ({@code Added}, {@code NoSuchComment}, or the exception), and
 * a line in the log for a run that threw. The runner calls it; no scenario knows it exists.
 *
 * <p>The tags carry names of classes only, never what a request held, so the endpoint stays free
 * of anything personal. The same shape as microservice-security's, on purpose: one query over the
 * estate's {@code orchestration.runs} reads every service alike.
 */
final class OrchestrationMetrics implements OrchestrationListener {

    private static final Logger LOG = LoggerFactory.getLogger(OrchestrationMetrics.class);

    private final MeterRegistry registry;

    OrchestrationMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void finished(Run run) {
        Timer.builder("orchestration.runs")
                .description("Runs of the service's scenarios, by name, kind and result")
                .tag("orchestration", run.orchestration())
                .tag("kind", run.kind())
                .tag("result", run.result())
                .tag("failed", String.valueOf(run.failed()))
                .register(registry)
                .record(run.took());
        if (run.failed()) {
            LOG.warn("{} ({}) failed with {} after {} ms",
                    run.orchestration(), run.kind(), run.result(), run.took().toMillis());
        }
    }
}
