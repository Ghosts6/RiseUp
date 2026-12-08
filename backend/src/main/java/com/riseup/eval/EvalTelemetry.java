package com.riseup.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * Trace exporter for one evaluation Input, built from that Input's OTLP settings (same approach as the
 * course's EvalTrace example). {@link #disabled()} is used when no settings are given (local tests).
 */
final class EvalTelemetry implements AutoCloseable {
    private final SdkTracerProvider provider;
    private final CheckedExporter exporter;

    private EvalTelemetry(SdkTracerProvider provider, CheckedExporter exporter) {
        this.provider = provider;
        this.exporter = exporter;
    }

    static EvalTelemetry fromSettings(JsonNode otlp) {
        if (otlp == null || !otlp.isObject() || !otlp.hasNonNull("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT")) {
            return disabled();
        }
        String endpoint = otlp.path("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT").asText();
        String protocol = otlp.path("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL").asText("http/protobuf");
        String headers = otlp.path("OTEL_EXPORTER_OTLP_TRACES_HEADERS").asText("");
        String prefix = "Authorization=";
        if (!"http/protobuf".equals(protocol) || !headers.startsWith(prefix + "Bearer ")) {
            throw new IllegalStateException("Expected the OTLP settings from the course runner");
        }
        SpanExporter delegate = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", headers.substring(prefix.length()))
                .setTimeout(Duration.ofSeconds(3))
                .build();
        CheckedExporter checked = new CheckedExporter(delegate);
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(checked))
                .build();
        return new EvalTelemetry(provider, checked);
    }

    static EvalTelemetry disabled() {
        return new EvalTelemetry(SdkTracerProvider.builder().build(), null);
    }

    Tracer tracer() {
        return provider.get("riseup.eval-session");
    }

    /** True only when spans were actually exported and every export succeeded. */
    boolean delivered() {
        if (exporter == null) {
            return false;
        }
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        return flushed
                && !exporter.exports.isEmpty()
                && CompletableResultCode.ofAll(exporter.exports).join(4, TimeUnit.SECONDS).isSuccess();
    }

    /** Runs {@code body} inside one invoke_agent span for the Input. */
    <T> T invokeAgent(String input, java.util.function.Supplier<T> body) {
        Span span = tracer().spanBuilder("invoke_agent riseup").startSpan();
        span.setAttribute("gen_ai.operation.name", "invoke_agent");
        span.setAttribute("gen_ai.agent.name", "RiseUp Agent");
        try (Scope ignored = span.makeCurrent()) {
            T result = body.get();
            span.setStatus(StatusCode.OK);
            return result;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    @Override
    public void close() {
        provider.close();
    }

    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> exports = new ConcurrentLinkedQueue<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            CompletableResultCode result = delegate.export(spans);
            exports.add(result);
            return result;
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
