package com.riseup.gui.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Agent chat history (runs with user.home redirected to build/test-home by the Gradle test task). */
class AgentChatStoreTest {
    private final AgentChatStore store = AgentChatStore.get();

    @Test void testsNeverTouchTheRealHomeDirectory() {
        assertThat(System.getProperty("user.home")).contains("test-home");
    }

    @Test void titleComesFromFirstUserMessageAndIsPersisted() throws Exception {
        store.startNew();
        store.touchActive(List.of(new AgentChatStore.Message("assistant", "Hi!"),
                new AgentChatStore.Message("user", "Set an alarm for 6:45 on weekdays with a trivia challenge please")));
        AgentChatStore.Conversation c = store.active();
        assertThat(c.title).hasSize(43).endsWith("…").startsWith("Set an alarm for 6:45");
        Path file = Path.of(System.getProperty("user.home"), ".riseup", "agent-chats.json");
        assertThat(Files.readString(file)).contains("Set an alarm for 6:45");
        assertThat(store.list().get(0).id).isEqualTo(c.id);              // most recent first
    }

    @Test void startNewReusesEmptyDraftAndDeleteKeepsOneConversation() {
        AgentChatStore.Conversation a = store.startNew();
        assertThat(store.startNew().id).isEqualTo(a.id);                  // still empty → reused
        store.touchActive(List.of(new AgentChatStore.Message("user", "hello")));
        AgentChatStore.Conversation b = store.startNew();
        assertThat(b.id).isNotEqualTo(a.id);
        store.setActive(a.id);
        assertThat(store.active().id).isEqualTo(a.id);
        store.setActive("unknown-id");
        assertThat(store.active().id).isEqualTo(a.id);

        for (AgentChatStore.Conversation c : store.list()) store.delete(c.id);
        assertThat(store.list()).hasSize(1);
        assertThat(store.active().messages).isEmpty();
        assertThat(store.active().title).isEqualTo("New chat");
    }
}
