package com.riseup.cli.commands;

import com.riseup.cli.api.ApiClient;
import com.riseup.cli.api.ApiException;
import com.riseup.cli.command.UserInputError;
import com.riseup.cli.config.ConnectionConfig;
import com.riseup.cli.support.FakeBackend;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhotoFilesAndApiTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};

    // ------------------------------------------------------------------ PhotoFiles (F02 CLI photo)

    @Test void pngIsAccepted(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("door.png");
        Files.write(f, PNG);
        assertThat(Base64.getDecoder().decode(PhotoFiles.readBase64(f.toString()))).isEqualTo(PNG);
    }

    @Test void missingFileIsUserError(@TempDir Path dir) {
        assertThatThrownBy(() -> PhotoFiles.readBase64(dir.resolve("nope.jpg").toString()))
                .isInstanceOf(UserInputError.class).hasMessageContaining("Cannot read photo");
    }

    @Test void tooSmallOrFakeHeaderIsRejected(@TempDir Path dir) throws Exception {
        Path tiny = dir.resolve("tiny.jpg");
        Files.write(tiny, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});           // exactly 3 bytes: header only
        assertThatThrownBy(() -> PhotoFiles.readBase64(tiny.toString())).hasMessageContaining("Only JPEG or PNG");
        Path gif = dir.resolve("anim.gif");
        Files.writeString(gif, "GIF89a.....");
        assertThatThrownBy(() -> PhotoFiles.readBase64(gif.toString())).hasMessageContaining("anim.gif");
    }

    @Test void sizeLimitBoundary(@TempDir Path dir) throws Exception {
        byte[] atLimit = new byte[PhotoFiles.MAX_BYTES];
        atLimit[0] = (byte) 0xFF; atLimit[1] = (byte) 0xD8; atLimit[2] = (byte) 0xFF;
        Path ok = dir.resolve("ok.jpg");
        Files.write(ok, atLimit);
        assertThat(PhotoFiles.readBase64(ok.toString())).isNotEmpty();

        byte[] over = new byte[PhotoFiles.MAX_BYTES + 1];
        System.arraycopy(atLimit, 0, over, 0, 3);
        Path big = dir.resolve("big.jpg");
        Files.write(big, over);
        assertThatThrownBy(() -> PhotoFiles.readBase64(big.toString())).hasMessageContaining("larger than 5 MB");
    }

    // ------------------------------------------------------------------ ApiClient / ApiException / config

    @Test void clientNormalisesBaseUrlAndDefaultsToken() {
        try (FakeBackend api = new FakeBackend()) {
            api.on("GET /api/health", "{\"status\":\"ok\"}");
            ApiClient c = new ApiClient(api.url() + "  ", " ");          // trailing slash + spaces, blank token
            assertThat(c.get("/api/health").path("status").asText()).isEqualTo("ok");
            assertThat(api.last("GET", "/api/health").auth()).isEqualTo("Bearer dev-token");
        }
    }

    @Test void emptyBodiesAndVerbs() {
        try (FakeBackend api = new FakeBackend()) {
            api.on("POST /api/x", "").on("PATCH /api/x", "{\"ok\":true}").on("DELETE /api/x", "");
            ApiClient c = new ApiClient(api.url(), "t");
            assertThat(c.post("/api/x", null).isNull()).isTrue();
            assertThat(api.last("POST", "/api/x").body()).isEqualTo("{}");
            assertThat(c.patch("/api/x", Map.of("a", 1)).path("ok").asBoolean()).isTrue();
            c.delete("/api/x");
            assertThat(api.called("DELETE", "/api/x")).isTrue();
            assertThat(c.mapper()).isNotNull();
        }
    }

    @Test void httpErrorsCarryStatus() {
        try (FakeBackend api = new FakeBackend()) {
            api.on("GET /api/x", 404, "{\"detail\":\"Alarm not found\"}");
            ApiClient c = new ApiClient(api.url(), "t");
            assertThatThrownBy(() -> c.get("/api/x")).isInstanceOfSatisfying(ApiException.class, e -> {
                assertThat(e.getStatus()).isEqualTo(404);
                assertThat(e.isUserError()).isTrue();
                assertThat(e.getMessage()).contains("Alarm not found");
            });
        }
    }

    @Test void apiExceptionClassification() {
        assertThat(new ApiException(500, "x").isUserError()).isFalse();
        assertThat(new ApiException(399, "x").isUserError()).isFalse();
        assertThat(new ApiException(400, "x").isUserError()).isTrue();
        assertThat(new ApiException(499, "x").isUserError()).isTrue();
        assertThat(new ApiException("plain").getStatus()).isZero();
        ApiException wrapped = new ApiException("io", new RuntimeException("cause"));
        assertThat(wrapped.getCause()).hasMessage("cause");
        assertThat(wrapped.getData()).isNull();
    }

    @Test void connectionConfigPrefersFlagsAndStripsSlash() {
        ConnectionConfig c = ConnectionConfig.resolve(" http://host:9000/ ", " tok ");
        assertThat(c.server()).isEqualTo("http://host:9000");
        assertThat(c.token()).isEqualTo("tok");
    }

    @Test void connectionConfigFallsBackToEnvOrDefaults() {
        ConnectionConfig c = ConnectionConfig.resolve(null, "");
        String envServer = System.getenv("RISEUP_SERVER");
        assertThat(c.server()).isEqualTo(envServer != null && !envServer.isBlank()
                ? envServer.trim().replaceAll("/$", "") : ConnectionConfig.DEFAULT_SERVER);
        assertThat(c.token()).isNotBlank();
    }
}
