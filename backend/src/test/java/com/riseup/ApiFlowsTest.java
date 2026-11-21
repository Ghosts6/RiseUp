package com.riseup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.riseup.repository.EmergencyContactRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** REST integration tests across controllers → services → JPA (H2) → observers. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ApiFlowsTest extends TestSupport {
    @Autowired EmergencyContactRepository contacts;

    record Resp(int status, JsonNode body, String raw) {}

    private Resp send(MockHttpServletRequestBuilder req, Object body) throws Exception {
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
        MvcResult r = mvc.perform(req).andReturn();
        String raw = r.getResponse().getContentAsString();
        JsonNode node = null;
        try { node = raw.isBlank() ? null : mapper.readTree(raw); } catch (Exception ignored) { }
        return new Resp(r.getResponse().getStatus(), node, raw);
    }

    private Resp get_(String path) throws Exception { return send(get(path), null); }
    private Resp post_(String path, Object body) throws Exception { return send(post(path), body); }

    private int reminder(String title, String due, String priority) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("title", title); b.put("due", due); b.put("priority", priority); b.put("category", "work");
        Resp r = post_("/api/reminders", b);
        assertThat(r.status()).as(r.raw()).isEqualTo(201);
        return r.body().get("id").asInt();
    }

    // ------------------------------------------------------------------ alarms (F01) edge cases

    @Nested class Alarms {
        @Test void twentyAlarmLimitIsEnforced() throws Exception {
            for (int i = 0; i < 20; i++) createAlarm(Map.of("time", String.format("%02d:%02d", 5 + i / 10, i)));
            Resp r = post_("/api/alarms", Map.of("time", "11:11"));
            assertThat(r.status()).isEqualTo(409);
            assertThat(r.body().get("detail").asText()).contains("Maximum alarms reached");
        }

        @Test void crudToggleAndNotFound() throws Exception {
            int id = createAlarm().get("id").asInt();
            Resp edited = send(patch("/api/alarms/" + id), Map.of("time", "06:30", "label", "Gym"));
            assertThat(edited.status()).isEqualTo(200);
            assertThat(edited.body().get("time").asText()).isEqualTo("06:30");
            assertThat(post_("/api/alarms/" + id + "/toggle", Map.of("active", false)).body().get("is_active").asBoolean()).isFalse();
            assertThat(post_("/api/alarms/" + id + "/toggle", null).body().get("is_active").asBoolean()).isTrue();
            assertThat(send(delete("/api/alarms/" + id), null).status()).isEqualTo(204);
            assertThat(get_("/api/alarms/" + id).status()).isEqualTo(404);
            assertThat(send(patch("/api/alarms/999"), Map.of("time", "06:30")).status()).isEqualTo(404);
        }

        @Test void invalidRepeatAndBadEditAreRejected() throws Exception {
            assertThat(post_("/api/alarms", Map.of("time", "07:00", "repeat_pattern", "hourly")).status()).isEqualTo(422);
            int id = createAlarm().get("id").asInt();
            Resp r = send(patch("/api/alarms/" + id), Map.of("time", "7am"));
            assertThat(r.status()).isEqualTo(422);
            assertThat(r.body().get("field").asText()).isEqualTo("time");
        }

        @Test void snoozeWhileRingingAndVerifyFlow() throws Exception {
            int id = createAlarm(Map.of("snooze_enabled", true)).get("id").asInt();
            post_("/api/alarms/" + id + "/trigger", null);
            Resp snoozed = post_("/api/alarms/" + id + "/snooze", null);
            assertThat(snoozed.status()).isEqualTo(200);
            assertThat(snoozed.body().get("snooze_count").asInt()).isEqualTo(1);

            post_("/api/alarms/" + id + "/trigger", null);
            Resp wrong = post_("/api/alarms/" + id + "/verify", wrongAnswer(id));
            assertThat(wrong.body().get("success").asBoolean()).isFalse();
            Resp ok = post_("/api/alarms/" + id + "/verify", solveChallenge(id));
            assertThat(ok.body().get("success").asBoolean()).as(ok.raw()).isTrue();
        }

        @Test void snoozeDisabledIsRejected() throws Exception {
            int id = createAlarm(Map.of("snooze_enabled", false)).get("id").asInt();
            post_("/api/alarms/" + id + "/trigger", null);
            assertThat(post_("/api/alarms/" + id + "/snooze", null).status()).isBetween(400, 499);
        }

        @Test void verifyingAnAlarmThatIsNotRingingFails() throws Exception {
            int id = createAlarm().get("id").asInt();
            assertThat(post_("/api/alarms/" + id + "/verify", Map.of("answer", "1")).status()).isBetween(400, 499);
        }
    }

    // ------------------------------------------------------------------ escalation webhooks (F05)

    @Nested class Webhooks {
        private void setPhone(String phone) throws Exception {
            assertThat(send(patch("/api/prefs"), Map.of("phone", phone)).status()).isEqualTo(200);
        }

        private String sms(String from, String body) throws Exception {
            return mvc.perform(post("/api/webhooks/twilio/sms").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .param("From", from).param("Body", body)).andReturn().getResponse().getContentAsString();
        }

        @Test void smsFromUnknownNumber() throws Exception {
            assertThat(sms("+19999999999", "AWAKE")).isEqualTo("Unknown number.");
        }

        @Test void smsAwakeAcknowledgesActiveEscalation() throws Exception {
            setPhone("+14165550123");
            assertThat(sms("+14165550123", "awake")).isEqualTo("Nothing to confirm right now.");
            int id = createAlarm().get("id").asInt();
            ringAndTimeout(id);
            assertThat(sms("+14165550123", " AWAKE ")).isEqualTo("Great, you're confirmed awake!");
            assertThat(getJson("/api/alarms/" + id + "/escalation").get("status").asText()).isNotEqualTo("escalating");
        }

        @Test void smsStopCallsRemovesCallChannel() throws Exception {
            setPhone("+14165550123");
            assertThat(sms("+14165550123", "Do not call me")).contains("will not call you");
            assertThat(getJson("/api/prefs").at("/preferences/enabled_channels").toString()).doesNotContain("\"call\"");
            assertThat(sms("+14165550123", "hello?")).contains("Reply AWAKE");
        }

        @Test void alexaRequests() throws Exception {
            JsonNode launch = post_("/api/webhooks/alexa", Map.of("request", Map.of("type", "LaunchRequest"))).body();
            assertThat(launch.at("/response/outputSpeech/text").asText()).startsWith("Welcome to RiseUp");
            JsonNode end = post_("/api/webhooks/alexa", Map.of("request", Map.of("type", "SessionEndedRequest"))).body();
            assertThat(end.at("/response/shouldEndSession").asBoolean()).isTrue();

            JsonNode noSlot = post_("/api/webhooks/alexa", Map.of("request", Map.of("type", "IntentRequest",
                    "intent", Map.of("slots", Map.of())))).body();
            assertThat(noSlot.at("/response/outputSpeech/text").asText()).contains("didn't catch");
            JsonNode plainEmpty = post_("/api/webhooks/alexa", Map.of("text", " ")).body();
            assertThat(plainEmpty.get("status").asText()).isEqualTo("needs_clarification");
        }

        @Test void alexaIntentSlotIsParsedIntoDraft() throws Exception {
            JsonNode r = post_("/api/webhooks/alexa", Map.of("request", Map.of("type", "IntentRequest",
                    "intent", Map.of("slots", Map.of("reminder", Map.of("value", "call mom tomorrow at 9am")))))).body();
            assertThat(r.at("/response/outputSpeech/text").asText()).startsWith("Got it: Call mom");
            assertThat(r.at("/sessionAttributes/riseup_parse/status").asText()).isEqualTo("ok");

            JsonNode plain = post_("/api/webhooks/alexa", Map.of("utterance", "call mom")).body();
            assertThat(plain.get("source").asText()).isEqualTo("alexa");
            assertThat(plain.get("status").asText()).isEqualTo("needs_clarification");
        }
    }

    // ------------------------------------------------------------------ escalation log + history (F04/F14)

    @Nested class EscalationAndHistory {
        @Test void listExplainAndHistory() throws Exception {
            int id = createAlarm().get("id").asInt();
            ringAndTimeout(id);
            JsonNode list = getJson("/api/escalations?limit=5");
            assertThat(list).isNotEmpty();
            int logId = list.get(0).get("id").asInt();
            JsonNode explain = getJson("/api/escalations/" + logId);
            assertThat(explain.toString()).contains("reasoning").contains("decided_by");

            JsonNode hist = getJson("/api/history?type=escalation");
            assertThat(hist.get("total").asInt()).isGreaterThan(0);
            assertThat(getJson("/api/history/escalation/" + logId).toString()).contains("reasoning");
            assertThat(getJson("/api/history/alarm/" + id)).isNotNull();
            assertThat(getJson("/api/history?since=7&page=1")).isNotNull();
        }

        @Test void unknownHistoryKindOrMissingIdAreErrors() throws Exception {
            assertThat(get_("/api/history/weather/1").status()).isEqualTo(422);
            assertThat(get_("/api/escalations/9999").status()).isEqualTo(404);
            assertThat(get_("/api/history/reminder/9999").status()).isEqualTo(404);
        }

        @Test void acknowledgeWithoutEscalationIs404() throws Exception {
            assertThat(post_("/api/escalations/acknowledge", Map.of("via", "cli")).status()).isEqualTo(404);
        }

        @Test void reminderHistoryAndExplain() throws Exception {
            int rid = reminder("Report", "2026-10-20T09:00:00", "high");
            post_("/api/reminders/" + rid + "/complete", null);
            assertThat(getJson("/api/history?type=reminder").get("total").asInt()).isGreaterThan(0);
            assertThat(getJson("/api/history/reminder/" + rid).toString()).contains("Report");
        }
    }

    // ------------------------------------------------------------------ prefs & contacts (F06)

    @Nested class Contacts {
        @Test void consentLifecycle() throws Exception {
            Resp added = post_("/api/contacts", Map.of("name", "Sam <b>", "phone", "+1 416 555 0123"));
            assertThat(added.status()).isEqualTo(201);
            assertThat(added.body().get("phone").asText()).isEqualTo("+14165550123");
            String link = added.body().get("consent_link").asText();
            String token = link.substring(link.lastIndexOf('/') + 1);

            String page = mvc.perform(get("/api/contacts/consent/" + token)).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("Hi Sam &lt;b&gt;").contains("You are now a RiseUp emergency contact.");
            assertThat(contacts.findAll().get(0).hasConsent()).isTrue();

            String declined = mvc.perform(get("/api/contacts/consent/" + token).param("answer", "no"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(declined).contains("You declined");

            int cid = added.body().get("id").asInt();
            assertThat(post_("/api/contacts/" + cid + "/test", null).status()).isEqualTo(200);
            assertThat(getJson("/api/contacts")).hasSize(1);
            assertThat(send(delete("/api/contacts/" + cid), null).status()).isEqualTo(204);
            assertThat(getJson("/api/contacts")).isEmpty();
        }

        @Test void badConsentTokenAndUnknownContact() throws Exception {
            assertThat(mvc.perform(get("/api/contacts/consent/nope")).andReturn().getResponse().getStatus()).isEqualTo(404);
            assertThat(send(delete("/api/contacts/42"), null).status()).isEqualTo(404);
            assertThat(post_("/api/contacts/42/test", null).status()).isEqualTo(404);
        }

        @Test void contactValidation() throws Exception {
            assertThat(post_("/api/contacts", Map.of("name", "", "phone", "+14165550123")).status()).isEqualTo(422);
            Resp bad = post_("/api/contacts", Map.of("name", "Bad", "phone", "123"));
            assertThat(bad.status()).isEqualTo(422);
            assertThat(bad.body().get("field").asText()).isEqualTo("phone");
        }

        @Test void prefsUpdateAndChannelTest() throws Exception {
            Resp r = send(patch("/api/prefs"), Map.of("enabled_channels", List.of("sms", "push"),
                    "quiet_hours_start", "22:00", "quiet_hours_end", "07:00", "checkin_delay_minutes", 10, "timezone", "Europe/London"));
            assertThat(r.status()).as(r.raw()).isEqualTo(200);
            JsonNode prefs = getJson("/api/prefs");
            assertThat(prefs.at("/preferences/enabled_channels").toString()).contains("sms").contains("push");
            assertThat(prefs.at("/preferences/quiet_hours_start").asText()).isEqualTo("22:00");
            assertThat(post_("/api/prefs/test", Map.of("channel", "sms")).body().get("channel").asText()).isEqualTo("sms");
            assertThat(send(patch("/api/prefs"), Map.of("quiet_hours_start", "25:00")).status()).isEqualTo(422);
            assertThat(send(patch("/api/prefs"), Map.of("enabled_channels", List.of("telegram"))).status()).isEqualTo(422);
            // exact shape the JavaFX Settings page saves (email is a reminder channel toggle)
            Resp gui = send(patch("/api/prefs"), Map.of("enabled_channels", List.of("push", "sms", "call", "alexa", "email"),
                    "escalation_order", List.of("call", "sms", "alexa", "push", "emergency_contact"),
                    "checkin_enabled", true, "checkin_delay_minutes", 10, "default_task_type", "object_detection"));
            assertThat(gui.status()).as(gui.raw()).isEqualTo(200);
            assertThat(send(patch("/api/prefs"), Map.of("timezone", "Mars/Base")).body().get("field").asText()).isEqualTo("timezone");
            assertThat(send(patch("/api/prefs"), Map.of("checkin_delay_minutes", 0)).status()).isEqualTo(422);
            assertThat(send(patch("/api/prefs"), Map.of("default_task_type", "sudoku")).status()).isEqualTo(422);
            assertThat(getJson("/api/prefs").at("/user/timezone").asText()).isEqualTo("Europe/London");   // unchanged by rejects
            assertThat(getJson("/api/prefs").get("warnings")).isEmpty();
            JsonNode none = send(patch("/api/prefs"), Map.of("enabled_channels", List.of())).body();
            assertThat(none.get("warnings").get(0).asText()).contains("will not escalate");
        }
    }

    // ------------------------------------------------------------------ reminders (F07-F09) edge cases

    @Nested class Reminders {
        @Test void listFiltersGetEditDelete() throws Exception {
            int a = reminder("Report", "2026-10-20T09:00:00", "high");
            reminder("Laundry", "2026-10-20T11:00:00", "low");
            assertThat(getJson("/api/reminders?priority=high")).hasSize(1);
            assertThat(getJson("/api/reminders?category=work")).hasSize(2);
            assertThat(getJson("/api/reminders?status=completed")).isEmpty();
            assertThat(getJson("/api/reminders/" + a).get("title").asText()).isEqualTo("Report");
            Resp edited = send(patch("/api/reminders/" + a), Map.of("title", "Final report", "priority", "critical"));
            assertThat(edited.body().get("priority").asText()).isEqualTo("critical");
            assertThat(send(delete("/api/reminders/" + a), null).status()).isEqualTo(204);
            assertThat(get_("/api/reminders/" + a).status()).isEqualTo(404);
        }

        @Test void validationErrors() throws Exception {
            assertThat(post_("/api/reminders", Map.of("title", "", "due", "2026-10-20T09:00:00")).status()).isEqualTo(422);
            assertThat(post_("/api/reminders", Map.of("title", "x", "due", "not a date")).status()).isEqualTo(422);
            Resp urgent = post_("/api/reminders", Map.of("title", "x", "due", "2026-10-20T09:00:00", "priority", "urgent"));
            assertThat(urgent.status()).isEqualTo(422);
            assertThat(urgent.body().get("field").asText()).isEqualTo("priority");
            Resp monthly = post_("/api/reminders", Map.of("title", "x", "due", "2026-10-20T09:00:00", "repeat_pattern", "monthly"));
            assertThat(monthly.status()).isEqualTo(422);
            assertThat(monthly.body().get("field").asText()).isEqualTo("repeat_pattern");
            assertThat(post_("/api/reminders", Map.of("title", "x", "due", "2026-10-20T09:00:00", "priority", "HIGH")).body()
                    .get("priority").asText()).isEqualTo("high");
            Resp past = post_("/api/reminders", Map.of("title", "x", "due", "2026-10-18T09:00:00"));
            assertThat(past.status()).isEqualTo(422);
            assertThat(past.body().get("suggestion").asText()).startsWith("2026-10-19");
        }

        @Test void recurringSeriesEditScopes() throws Exception {
            Resp r = post_("/api/reminders", Map.of("title", "Stretch", "due", "2026-10-20T09:00:00", "repeat_pattern", "daily"));
            int id = r.body().get("id").asInt();
            assertThat(send(patch("/api/reminders/" + id + "?scope=series"), Map.of("title", "x")).status()).isEqualTo(422);
            assertThat(send(patch("/api/reminders/" + id), Map.of("priority", "someday")).status()).isEqualTo(422);
            Resp series = send(patch("/api/reminders/" + id + "?scope=all"), Map.of("title", "Stretch more"));
            assertThat(series.status()).as(series.raw()).isEqualTo(200);
            assertThat(series.body().get("title").asText()).isEqualTo("Stretch more");
            post_("/api/reminders/" + id + "/complete", null);
            assertThat(getJson("/api/reminders?status=open").toString()).contains("Stretch more");   // next occurrence spawned
        }

        @Test void priorityPreviewOrdersDueReminders() throws Exception {
            // the preview covers reminders due within the next hour (now = 06:00 Toronto)
            reminder("Low thing", "2026-10-19T06:20:00", "low");
            reminder("Critical thing", "2026-10-19T06:40:00", "critical");
            reminder("Tomorrow thing", "2026-10-20T06:40:00", "critical");
            JsonNode p = getJson("/api/reminders/priority-preview");
            assertThat(p.get("order")).hasSize(2);
            assertThat(p.get("order").get(0).get("title").asText()).isEqualTo("Critical thing");
            assertThat(p.get("decided_by").asText()).startsWith("llm:mock");
        }

        @Test void naturalLanguageParseStatuses() throws Exception {
            assertThat(post_("/api/reminders/parse", Map.of("text", "call mom tomorrow at 9am")).body().get("status").asText())
                    .isEqualTo("ok");
            assertThat(post_("/api/reminders/parse", Map.of("text", "call mom")).body().get("status").asText())
                    .isEqualTo("needs_clarification");
            assertThat(post_("/api/reminders/parse", Map.of("text", "")).body().get("status").asText())
                    .isIn("needs_clarification", "failed");
        }

        @Test void alreadyDoneAndSnoozeDefaults() throws Exception {
            int id = reminder("Pay bill", "2026-10-20T09:00:00", "medium");
            Resp snoozed = post_("/api/reminders/" + id + "/snooze", Map.of());
            assertThat(snoozed.status()).isEqualTo(200);
            Resp done = post_("/api/reminders/" + id + "/complete", Map.of("already_done", true));
            assertThat(done.body().get("status").asText()).isEqualTo("completed");
            assertThat(post_("/api/reminders/" + id + "/snooze", Map.of("minutes", 5)).status()).isBetween(400, 499);
        }
    }

    // ------------------------------------------------------------------ insights (F11-F13), system, agent (F15/F16)

    @Nested class InsightsSystemAgent {
        @Test void statsRangesAndValidation() throws Exception {
            for (String range : List.of("7d", "30d", "90d")) assertThat(get_("/api/stats?range=" + range).status()).isEqualTo(200);
            assertThat(get_("/api/stats?range=2w").status()).isEqualTo(422);
            assertThat(getJson("/api/profile")).isNotNull();
            assertThat(post_("/api/profile/recompute", null).status()).isEqualTo(200);
        }

        @Test void recommendationsGenerateAcceptDismiss() throws Exception {
            JsonNode gen = post_("/api/recommendations/generate", null).body();
            assertThat(gen.get("items")).isNotEmpty();
            int first = gen.get("items").get(0).get("id").asInt();
            assertThat(getJson("/api/recommendations")).isNotEmpty();
            Resp accepted = post_("/api/recommendations/" + first + "/accept", null);
            assertThat(accepted.status()).as(accepted.raw()).isEqualTo(200);
            assertThat(accepted.body().get("status").asText()).isEqualTo("accepted");
            assertThat(post_("/api/recommendations/" + first + "/dismiss", null).status()).isBetween(400, 499);
            assertThat(post_("/api/recommendations/9999/accept", null).status()).isEqualTo(404);
        }

        @Test void meAndNotifications() throws Exception {
            assertThat(getJson("/api/me").get("timezone").asText()).isNotBlank();
            int id = createAlarm().get("id").asInt();
            ringAndTimeout(id);
            JsonNode notes = getJson("/api/notifications");
            assertThat(notes).isNotEmpty();
            assertThat(post_("/api/notifications/read", null).status()).isEqualTo(200);
            assertThat(getJson("/api/notifications?unread=true")).isEmpty();
        }

        @Test void agentToolsCreateAndValidate() throws Exception {
            Resp alarm = post_("/api/agent/tools/execute", Map.of("tool", "create_alarm",
                    "args", Map.of("time", "06:45", "repeat_pattern", "weekdays", "verification_task_type", "trivia")));
            assertThat(alarm.status()).as(alarm.raw()).isEqualTo(200);
            assertThat(alarm.body().get("message").asText()).isEqualTo("Alarm set for 06:45.");
            assertThat(alarm.body().at("/alarm/verification_task_type").asText()).isEqualTo("trivia");

            Resp rem = post_("/api/agent/tools/execute", Map.of("tool", "create_reminder",
                    "args", Map.of("title", "Call mom", "due", "2026-10-20T09:00")));
            assertThat(rem.status()).as(rem.raw()).isEqualTo(200);
            assertThat(post_("/api/agent/tools/execute", Map.of("tool", "list_today")).status()).isEqualTo(200);

            assertThat(post_("/api/agent/tools/execute", Map.of("tool", "create_alarm", "args", Map.of())).status()).isEqualTo(400);
            assertThat(post_("/api/agent/tools/execute", Map.of("tool", "drop_tables")).status()).isEqualTo(400);
            assertThat(post_("/api/agent/tools/execute", Map.of("tool", "create_alarm",
                    "args", Map.of("time", "6:45pm"))).status()).isEqualTo(400);
        }

        @Test void agentChatAndBriefing() throws Exception {
            JsonNode reply = post_("/api/agent/chat", Map.of("message", "how do challenges work?")).body();
            assertThat(reply.get("provider").asText()).isEqualTo("llm:mock");
            JsonNode remind = post_("/api/agent/chat", Map.of("message", "remind me to call mom tomorrow at 9am")).body();
            assertThat(remind.at("/proposed_action/tool").asText()).isEqualTo("create_reminder");
            assertThat(post_("/api/agent/chat", Map.of("message", "")).status()).isEqualTo(400);
            createAlarm();
            JsonNode brief = getJson("/api/agent/briefing");
            assertThat(brief.get("summary").asText()).isNotBlank();
            assertThat(brief.get("alarms")).isNotEmpty();
        }
    }
}
