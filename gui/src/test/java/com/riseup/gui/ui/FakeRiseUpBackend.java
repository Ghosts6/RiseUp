package com.riseup.gui.ui;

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
 * Canned RiseUp API for GUI tests. Every page's initial GET is answered with realistic data; tests override
 * individual routes and inspect the requests the GUI sent.
 */
public final class FakeRiseUpBackend implements AutoCloseable {
    public record Call(String method, String path, String body) {}

    private final MockWebServer server = new MockWebServer();
    private final Map<String, MockResponse> routes = new ConcurrentHashMap<>();
    public final List<Call> calls = new CopyOnWriteArrayList<>();

    public static final String ALARM = """
        {"id":3,"time":"07:30","label":"Work","is_active":true,"status":"scheduled","repeat_pattern":"weekdays",
         "verification_task_type":"math","custom_task_text":"{\\"difficulty\\":\\"hard\\",\\"questions\\":2}",
         "snooze_enabled":true,"sound":"classic","vibration":"medium","next_trigger_local":"2026-11-09 07:30"}""";
    public static final String REMINDER = """
        {"id":11,"title":"Buy milk","notes":null,"due_at":"2026-11-09T14:00Z","due_local":"2026-11-09 09:00",
         "priority":"high","category":"task","repeat_pattern":"none","notification_type":"push","status":"scheduled",
         "escalation_level":0,"snooze_count":0,"source":"form","extra_times":[],"extra_times_local":[]}""";

    public FakeRiseUpBackend() {
        on("GET /api/alarms", "[" + ALARM + "]");
        on("GET /api/alarms/3", ALARM);
        on("GET /api/reminders", "[" + REMINDER + "]");
        on("GET /api/reminders?status=open", "[" + REMINDER + "]");
        on("GET /api/agent/briefing", """
            {"summary":"1 alarm and 1 task today.","alarms":[{"time":"07:30","label":"Work"}],
             "reminders":[{"due_local":"09:00","title":"Buy milk","priority":"high"}],"high_priority":[],"pending_checkins":[]}""");
        on("GET /api/notifications", """
            [{"id":1,"title":"Alarm ringing","body":"Work","created_at":"2026-11-08T12:00:00Z","read":false}]""");
        on("GET /api/health", "{\"status\":\"ok\",\"llm\":{\"chat\":\"openai:gpt-6-luna\"},\"integrations\":{\"twilio\":\"mock\"}}");
        on("GET /api/prefs", """
            {"user":{"id":1,"name":"Kia","phone":"+14165550123","timezone":"America/Toronto","email":"k@example.com"},
             "preferences":{"enabled_channels":["push","sms","call"],"escalation_order":["call","sms","alexa","push","emergency_contact"],
               "quiet_hours_start":"22:00","quiet_hours_end":"07:00","checkin_enabled":true,"checkin_delay_minutes":10,
               "default_task_type":"math"},
             "contacts":[{"id":5,"name":"Sam","phone":"+14165550199","consent_status":"granted","consent_link":"http://x/c/abc"}],
             "warnings":[],"integrations":{"twilio":"mock","alexa":"mock"},"llm":{"chat":"openai"}}""");
        on("GET /api/profile", """
            {"data_status":"ready","alarm_patterns":{"typical_wake_hour":7,"wake_hour_histogram":{"6":2,"7":5}},
             "verification_stats":{"verified":7,"failed_attempts":2,"missed":1,"triggered":9},
             "escalation_stats":{"sms":{"attempts":4,"successes":3,"success_rate":0.75}},
             "task_completion_rates":{"task":{"events":5,"completed":4,"completion_rate":0.8}}}""");
        on("GET /api/stats?range=7d", "{\"range_days\":7,\"wake_success_rate\":0.8,\"alarms\":{\"verified\":5},\"reminders\":{\"completed\":4}}");
        on("GET /api/stats?range=30d", "{\"range_days\":30,\"wake_success_rate\":0.8,\"alarms\":{\"verified\":5},\"reminders\":{\"completed\":4}}");
        on("GET /api/recommendations", "[{\"id\":1,\"type\":\"enable_sms\",\"title\":\"Enable SMS fallback\",\"rationale\":\"SMS helps\",\"status\":\"pending\",\"change\":{\"add_channel\":\"sms\"}}]");
        // same shape HistoryService.list returns (kind, id, event, created_at, details)
        on("GET /api/history?page=1", """
            {"page":1,"page_size":20,"total":1,"items":[{"kind":"escalation","id":9,"event":"sent",
             "created_at":"2026-11-08T12:02:00Z","details":{"id":9,"method":"sms","status":"sent"}}]}""");
        on("GET /api/history/escalation/9", "{\"kind\":\"escalation\",\"id\":9,\"method\":\"sms\",\"reasoning\":\"SMS worked before\",\"decided_by\":\"llm:claude\",\"fallback_used\":false}");
        on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"status\":\"ringing\",\"label\":\"Work\",\"challenge\":{\"type\":\"math\",\"question\":\"Solve: (2 + 3) + 1\",\"input\":\"number\"}}");
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest r) {
                String path = r.getPath();
                calls.add(new Call(r.getMethod(), path, r.getBody().readUtf8()));
                MockResponse exact = routes.get(r.getMethod() + " " + path);
                if (exact != null) return exact;
                String noQuery = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
                MockResponse loose = routes.get(r.getMethod() + " " + noQuery + "*");
                if (loose != null) return loose;
                if (!"GET".equals(r.getMethod())) return json(200, "{}");
                if (noQuery.startsWith("/api/history")) return routes.get("GET /api/history?page=1");
                return json(200, "[]");
            }
        });
        try { server.start(); } catch (IOException e) { throw new IllegalStateException(e); }
    }

    private static MockResponse json(int code, String body) {
        return new MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body);
    }

    public FakeRiseUpBackend on(String route, String body) { return on(route, 200, body); }

    public FakeRiseUpBackend on(String route, int code, String body) {
        routes.put(route, json(code, body));
        return this;
    }

    public String url() { return server.url("/").toString(); }

    public List<Call> sent(String method, String pathPrefix) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathPrefix)).toList();
    }

    @Override public void close() {
        try { server.shutdown(); } catch (IOException ignored) { }
    }
}
