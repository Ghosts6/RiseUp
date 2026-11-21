package com.riseup.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.riseup.config.RiseUpProperties;
import com.riseup.domain.EmergencyContactEntity;
import com.riseup.domain.UserEntity;
import com.riseup.domain.UserPreferencesEntity;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** F05 Adapter pattern: ToolManager routing, emergency-contact policy, mock tools and live vendor adapters. */
class ToolLayerTest {

    /** Recording Tool double: fails the first {@code failures} calls. */
    static final class Recorder implements Tool {
        final String name; final boolean mock; int failures;
        final List<Map<String, Object>> calls = new ArrayList<>();
        Recorder(String name, boolean mock, int failures) { this.name = name; this.mock = mock; this.failures = failures; }
        @Override public String getName() { return name; }
        @Override public boolean isMock() { return mock; }
        @Override public ToolResult execute(Map<String, Object> payload) {
            calls.add(payload);
            boolean ok = failures-- <= 0;
            return new ToolResult(ok, String.valueOf(payload.getOrDefault("action", name)), ok ? "ok" : "down", "id-" + calls.size());
        }
    }

    private final Recorder twilio = new Recorder("twilio", true, 0);
    private final Recorder alexa = new Recorder("alexa", true, 0);
    private final Recorder firebase = new Recorder("firebase", true, 0);
    private final ToolManager tools = new ToolManager(twilio, alexa, firebase, 3, new RiseUpProperties());

    private static UserEntity user(String phone) {
        UserEntity u = new UserEntity();
        u.setId(7); u.setName("Kia"); u.setPhone(phone); u.setEmail("kia@example.com");
        return u;
    }

    private static EmergencyContactEntity contact(String status) {
        EmergencyContactEntity c = new EmergencyContactEntity();
        c.setName("Sam"); c.setPhone("+14165550199"); c.setConsentStatus(status);
        return c;
    }

    @Nested class Escalation {
        @Test void callAndSmsGoThroughTwilioWithDefaultMessages() {
            assertThat(tools.executeEscalation("call", user("+1416"), new UserPreferencesEntity(), null).isSuccess()).isTrue();
            assertThat(tools.executeEscalation("sms", user("+1416"), new UserPreferencesEntity(), null, "custom").isSuccess()).isTrue();
            assertThat(twilio.calls.get(0)).containsEntry("action", "call").containsEntry("message", ToolManager.ESCALATION_MESSAGES.get("call"));
            assertThat(twilio.calls.get(1)).containsEntry("action", "sms").containsEntry("message", "custom");
        }

        @Test void phoneChannelsNeedAPhoneNumber() {
            for (String m : List.of("call", "sms")) {
                ToolResult r = tools.executeEscalation(m, user(" "), new UserPreferencesEntity(), null);
                assertThat(r.isSuccess()).isFalse();
                assertThat(r.getDetail()).isEqualTo("No phone number on file");
            }
            assertThat(twilio.calls).isEmpty();
            assertThat(tools.channelReady("sms", user(null), null)).isFalse();
            assertThat(tools.channelReady("call", user("+1"), null)).isTrue();
            assertThat(tools.channelReady("alexa", user(null), null)).isTrue();
        }

        @Test void alexaPushAndUnknownMethods() {
            assertThat(tools.executeEscalation("alexa", user(null), new UserPreferencesEntity(), null).isSuccess()).isTrue();
            assertThat(alexa.calls.get(0).get("message")).isEqualTo(ToolManager.ESCALATION_MESSAGES.get("alexa"));
            ToolResult push = tools.executeEscalation("push", user(null), new UserPreferencesEntity(), null);
            assertThat(push.getChannel()).isEqualTo("push");
            assertThat(firebase.calls.get(0)).containsEntry("token", "web-7");      // mock push uses a web token
            ToolResult pigeon = tools.executeEscalation("pigeon", user(null), new UserPreferencesEntity(), null);
            assertThat(pigeon.isSuccess()).isFalse();
            assertThat(pigeon.getDetail()).contains("Unknown escalation method");
        }

        @Test void livePushWithoutDeviceTokenFailsCleanly() {
            Recorder liveFirebase = new Recorder("firebase", false, 0);
            ToolManager live = new ToolManager(twilio, alexa, liveFirebase, 3, new RiseUpProperties());
            ToolResult r = live.sendPushNotification(user(null), new UserPreferencesEntity(), "t", "b");
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.getDetail()).contains("No push token");
            assertThat(liveFirebase.calls).isEmpty();
            UserPreferencesEntity withToken = new UserPreferencesEntity();
            withToken.setPushToken("device-1");
            assertThat(live.sendPushNotification(user(null), withToken, "t", "b").isSuccess()).isTrue();
            assertThat(live.mode()).containsEntry("firebase", "live").containsEntry("twilio", "mock");
        }
    }

    @Nested class EmergencyContact {
        @Test void onlyConsentingContactsAreUsed() {
            assertThat(tools.contactEmergency(user("+1"), null).getDetail()).isEqualTo("No consenting emergency contact");
            assertThat(tools.contactEmergency(user("+1"), contact("pending")).isSuccess()).isFalse();
            assertThat(tools.channelReady("emergency_contact", user("+1"), contact("pending"))).isFalse();
            assertThat(tools.channelReady("emergency_contact", user("+1"), contact("granted"))).isTrue();
            assertThat(twilio.calls).isEmpty();
        }

        @Test void retriesUpToConfiguredAttempts() {
            twilio.failures = 2;
            ToolResult r = tools.contactEmergency(user("+1"), contact("granted"));
            assertThat(r.isSuccess()).isTrue();
            assertThat(r.getData()).containsEntry("attempts", 3);
            assertThat(twilio.calls).hasSize(3);
            assertThat(twilio.calls.get(0)).containsEntry("to", "+14165550199");
            assertThat(String.valueOf(twilio.calls.get(0).get("message"))).contains("Kia is not responding");
        }

        @Test void givesUpAfterAttempts() {
            twilio.failures = 99;
            ToolResult r = tools.executeEscalation("emergency_contact", user("+1"), new UserPreferencesEntity(), contact("granted"));
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.getDetail()).isEqualTo("Sam unreachable after 3 attempts");
        }

        @Test void namelessUserStillGetsReadableMessage() {
            UserEntity u = user("+1");
            u.setName(null);
            tools.contactEmergency(u, contact("granted"));
            assertThat(String.valueOf(twilio.calls.get(0).get("message"))).startsWith("RiseUp alert: your contact is not responding");
        }
    }

    @Nested class Reminders {
        @Test void reminderChannels() {
            UserEntity u = user("+1416");
            assertThat(tools.sendReminder(u, new UserPreferencesEntity(), "push", "T", "B").isSuccess()).isTrue();
            assertThat(tools.sendReminder(u, new UserPreferencesEntity(), "sms", "T", "B").isSuccess()).isTrue();
            assertThat(twilio.calls.get(0)).containsEntry("message", "T: B");
            assertThat(tools.sendReminder(u, new UserPreferencesEntity(), "call", "T", "B").isSuccess()).isTrue();
            assertThat(tools.sendReminder(u, new UserPreferencesEntity(), "email", "T", "B").getDetail()).contains("mock");
            assertThat(tools.sendReminder(u, new UserPreferencesEntity(), "fax", "T", "B").getDetail()).contains("Unsupported");
            assertThat(tools.sendReminder(user(null), new UserPreferencesEntity(), "call", "T", "B").isSuccess()).isFalse();
            assertThat(tools.sendReminder(user(null), new UserPreferencesEntity(), "sms", "T", "B").isSuccess()).isFalse();
            assertThat(tools.sendEmail(" ", "s", "b").getDetail()).isEqualTo("No email");
        }
    }

    @Nested class Mocks {
        @Test void mockToolsRecordAndSimulateFailures() {
            MockTools.MockTwilioClient tw = new MockTools.MockTwilioClient(Set.of("call"));
            assertThat(tw.isMock()).isTrue();
            assertThat(tw.execute(Map.of("action", "sms", "to", "+1", "message", "hi")).isSuccess()).isTrue();
            ToolResult call = tw.execute(Map.of("action", "call", "to", "+1"));
            assertThat(call.isSuccess()).isFalse();
            assertThat(call.getDetail()).contains("simulated call failure");
            assertThat(tw.sent).hasSize(2);
            assertThat(new MockTools.MockAlexaClient(null).execute(Map.of("message", "x")).getExternalId()).startsWith("mock-");
            assertThat(new MockTools.MockFirebaseClient(Set.of("push")).execute(Map.of("token", "t", "title", "a", "body", "b")).isSuccess())
                    .isFalse();
        }

        @Test void managerBuiltFromPropertiesUsesMocksWithoutKeys() {
            RiseUpProperties p = new RiseUpProperties();
            ToolManager fromProps = new ToolManager(p);
            assertThat(fromProps.mode()).containsEntry("twilio", "mock").containsEntry("alexa", "mock")
                    .containsEntry("firebase", "mock").containsEntry("email", "mock");
            assertThat(fromProps.getTwilio().getName()).isEqualTo("twilio");
            assertThat(fromProps.getProperties()).isSameAs(p);
        }
    }

    // ------------------------------------------------------------------ live adapters over HTTP

    @Nested class LiveVendors {
        @Test void twilioSmsPostsFormWithBasicAuth() throws Exception {
            try (MockWebServer s = new MockWebServer()) {
                s.enqueue(new MockResponse().setResponseCode(201).setBody("{\"sid\":\"SM1\"}"));
                var tw = new LiveAdapters.TwilioClient("AC123", "secret", "+15550000000", s.url("").toString().replaceAll("/$", ""));
                ToolResult r = tw.execute(Map.of("action", "sms", "to", "+14165550123", "message", "Wake up!"));
                assertThat(r.isSuccess()).isTrue();
                assertThat(r.getChannel()).isEqualTo("sms");
                RecordedRequest req = s.takeRequest(5, TimeUnit.SECONDS);
                assertThat(req.getPath()).isEqualTo("/2010-04-01/Accounts/AC123/Messages.json");
                assertThat(req.getHeader("Authorization")).isEqualTo("Basic " + java.util.Base64.getEncoder()
                        .encodeToString("AC123:secret".getBytes(StandardCharsets.UTF_8)));
                String form = URLDecoder.decode(req.getBody().readUtf8(), StandardCharsets.UTF_8);
                assertThat(form).contains("To=+14165550123").contains("Body=Wake up!");
            }
        }

        @Test void twilioCallEscapesTwiml() throws Exception {
            try (MockWebServer s = new MockWebServer()) {
                s.enqueue(new MockResponse().setResponseCode(201));
                var tw = new LiveAdapters.TwilioClient("AC1", "t", "+1", s.url("").toString().replaceAll("/$", ""));
                tw.execute(Map.of("action", "call", "to", "+1416", "message", "Sam & Alex <say \"hi\">"));
                RecordedRequest req = s.takeRequest(5, TimeUnit.SECONDS);
                assertThat(req.getPath()).endsWith("/Calls.json");
                String form = URLDecoder.decode(req.getBody().readUtf8(), StandardCharsets.UTF_8);
                assertThat(form).contains("<Say>Sam &amp; Alex &lt;say &quot;hi&quot;&gt;</Say>");
            }
        }

        @Test void twilioErrorsAreReportedNotThrown() throws Exception {
            try (MockWebServer s = new MockWebServer()) {
                s.enqueue(new MockResponse().setResponseCode(401).setBody("{\"message\":\"Authenticate\"}"));
                var tw = new LiveAdapters.TwilioClient("AC1", "bad", "+1", s.url("").toString().replaceAll("/$", ""));
                ToolResult r = tw.execute(Map.of("action", "sms", "to", "+1", "message", "x"));
                assertThat(r.isSuccess()).isFalse();
                assertThat(r.getDetail()).contains("Authenticate");
            }
            ToolResult offline = new LiveAdapters.TwilioClient("AC1", "t", "+1", "http://127.0.0.1:1")
                    .execute(Map.of("action", "call", "to", "+1", "message", "x"));
            assertThat(offline.isSuccess()).isFalse();
            assertThat(offline.getChannel()).isEqualTo("call");
            assertThat(new LiveAdapters.TwilioClient("a", "b", "c").getName()).isEqualTo("twilio");
        }

        @Test void alexaSendsValidJsonEvenWithSpecialCharacters() throws Exception {
            try (MockWebServer s = new MockWebServer()) {
                s.enqueue(new MockResponse().setResponseCode(200));
                var alexaLive = new LiveAdapters.AlexaClient("code-1", s.url("/notify").toString());
                assertThat(alexaLive.execute(Map.of("message", "Line 1\nsay \"up\" \\ now")).isSuccess()).isTrue();
                var body = new ObjectMapper().readTree(s.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
                assertThat(body.path("notification").asText()).isEqualTo("Line 1\nsay \"up\" \\ now");
                assertThat(body.path("accessCode").asText()).isEqualTo("code-1");
                s.enqueue(new MockResponse().setResponseCode(500).setBody("oops"));
                assertThat(alexaLive.execute(Map.of("message", "x")).getDetail()).isEqualTo("oops");
            }
            assertThat(new LiveAdapters.AlexaClient("k", "http://127.0.0.1:1/x").execute(Map.of()).isSuccess()).isFalse();
            assertThat(new LiveAdapters.AlexaClient("k", "u").getName()).isEqualTo("alexa");
        }

        @Test void firebaseQueuesPush() {
            LiveAdapters.FirebaseClient fb = new LiveAdapters.FirebaseClient("AIzaKey");
            assertThat(fb.getName()).isEqualTo("firebase");
            assertThat(fb.isMock()).isFalse();
            assertThat(fb.execute(Map.of("token", "t")).getDetail()).isEqualTo("push queued");
        }
    }
}
