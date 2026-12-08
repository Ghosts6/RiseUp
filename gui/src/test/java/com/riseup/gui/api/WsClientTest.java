package com.riseup.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Live-event socket: token in the query string, JSON events delivered, garbage ignored, reconnect after drop. */
class WsClientTest {

    static final class FakeServer extends WebSocketServer {
        final BlockingQueue<String> paths = new LinkedBlockingQueue<>();
        final CountDownLatch started = new CountDownLatch(1);
        FakeServer() { super(new InetSocketAddress("127.0.0.1", 0)); setReuseAddr(true); }
        @Override public void onOpen(WebSocket conn, ClientHandshake hs) {
            paths.add(hs.getResourceDescriptor());
            conn.send("not json");
            conn.send("{\"type\":\"status\",\"subject_type\":\"alarm\",\"subject_id\":3,\"status\":\"ringing\"}");
        }
        @Override public void onClose(WebSocket conn, int code, String reason, boolean remote) { }
        @Override public void onMessage(WebSocket conn, String message) { }
        @Override public void onError(WebSocket conn, Exception ex) { }
        @Override public void onStart() { started.countDown(); }
    }

    @Test void receivesEventsAndReconnectsAfterServerDropsConnection() throws Exception {
        FakeServer server = new FakeServer();
        server.start();
        assertThat(server.started.await(5, TimeUnit.SECONDS)).isTrue();
        BlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();
        WsClient ws = new WsClient("http://127.0.0.1:" + server.getPort() + "/", "tok en&1");
        try {
            ws.connect(events::add);
            assertThat(server.paths.poll(5, TimeUnit.SECONDS)).isEqualTo("/ws?token=tok+en%261");
            JsonNode e = events.poll(5, TimeUnit.SECONDS);
            assertThat(e).isNotNull();
            assertThat(e.path("status").asText()).isEqualTo("ringing");        // "not json" was skipped

            server.getConnections().forEach(WebSocket::close);                 // simulate backend restart
            assertThat(server.paths.poll(8, TimeUnit.SECONDS)).as("reconnected").isEqualTo("/ws?token=tok+en%261");
        } finally {
            ws.close();
            server.stop(1000);
        }
    }

    @Test void closeBeforeConnectIsSafe() {
        WsClient ws = new WsClient("http://127.0.0.1:1", "t");
        ws.close();
        ws.connect(n -> { });   // closed client does not open a socket
        ws.close();
    }
}
