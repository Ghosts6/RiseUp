package com.riseup.cli.support;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process stand-in for the RiseUp REST API. Routes are "METHOD /path" (path including query);
 * unknown routes answer 404 so a test fails loudly when the CLI calls something unexpected.
 */
public final class FakeBackend implements AutoCloseable {
    public record Call(String method, String path, String body, String auth) {}

    private final MockWebServer server = new MockWebServer();
    private final Map<String, MockResponse> routes = new ConcurrentHashMap<>();
    private final Map<String, List<MockResponse>> sequences = new ConcurrentHashMap<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    public FakeBackend() {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest r) {
                String key = r.getMethod() + " " + r.getPath();
                calls.add(new Call(r.getMethod(), r.getPath(), r.getBody().readUtf8(), r.getHeader("Authorization")));
                List<MockResponse> seq = sequences.get(key);
                if (seq != null && !seq.isEmpty()) return seq.size() == 1 ? seq.get(0) : seq.remove(0);
                MockResponse resp = routes.get(key);
                return resp != null ? resp : new MockResponse().setResponseCode(404).setBody("{\"detail\":\"no route " + key + "\"}");
            }
        });
        try { server.start(); } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public String url() { return server.url("/").toString(); }

    public FakeBackend on(String route, String json) { return on(route, 200, json); }

    public FakeBackend on(String route, int status, String json) {
        routes.put(route, new MockResponse().setResponseCode(status)
                .setHeader("Content-Type", "application/json").setBody(json));
        return this;
    }

    /** A canned reply with a non-200 status, for use in {@link #onSequence}. */
    public record Reply(int status, String json) {}

    public static Reply status(int status, String json) { return new Reply(status, json); }

    /** Successive calls to the route get these replies in order (String = 200 JSON); the last one repeats. */
    public FakeBackend onSequence(String route, Object... replies) {
        List<MockResponse> list = new CopyOnWriteArrayList<>();
        for (Object o : replies) {
            Reply r = o instanceof Reply rr ? rr : new Reply(200, (String) o);
            list.add(new MockResponse().setResponseCode(r.status())
                    .setHeader("Content-Type", "application/json").setBody(r.json()));
        }
        sequences.put(route, list);
        return this;
    }

    public List<Call> calls() { return calls; }

    public Call last(String method, String pathPrefix) {
        for (int i = calls.size() - 1; i >= 0; i--) {
            Call c = calls.get(i);
            if (c.method().equals(method) && c.path().startsWith(pathPrefix)) return c;
        }
        throw new AssertionError("No " + method + " " + pathPrefix + " call. Calls: " + calls);
    }

    public boolean called(String method, String pathPrefix) {
        return calls.stream().anyMatch(c -> c.method().equals(method) && c.path().startsWith(pathPrefix));
    }

    @Override public void close() {
        try { server.shutdown(); } catch (IOException ignored) { }
    }
}
