package com.riseup.gui.ui;

import com.riseup.gui.api.ApiClient;
import com.riseup.gui.api.WsClient;
import com.riseup.gui.theme.ThemeManager;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextInputControl;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.testfx.api.FxRobot;
import org.testfx.api.FxToolkit;
import org.testfx.util.WaitForAsyncUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Boots the real MainShell headlessly against {@link FakeRiseUpBackend}; helpers find nodes by visible text. */
public abstract class GuiTestSupport {
    protected FakeRiseUpBackend backend;
    protected MainShell shell;
    protected final FxRobot robot = new FxRobot();
    protected Stage stage;

    /** Override to add routes before the shell (and dashboard) load. */
    protected void routes(FakeRiseUpBackend b) { }

    @BeforeEach
    void boot() throws Exception {
        stage = FxToolkit.registerPrimaryStage();
        backend = new FakeRiseUpBackend();
        routes(backend);
        FxToolkit.setupStage(st -> {
            ApiClient api = new ApiClient(backend.url(), "dev-token");
            shell = new MainShell(api, new WsClient(backend.url(), "dev-token"), new ThemeManager());
            Scene scene = new Scene(shell, 1280, 900);
            scene.getStylesheets().add(getClass().getResource("/css/app.css").toExternalForm());
            st.setScene(scene);
            st.show();
        });
        WaitForAsyncUtils.waitForFxEvents();
    }

    @AfterEach void stopBackend() throws Exception {
        FxToolkit.cleanupStages();
        backend.close();
    }

    protected void fx(Runnable r) {
        robot.interact(r);
        WaitForAsyncUtils.waitForFxEvents();
    }

    protected void go(String page) { fx(() -> shell.navigate(page)); }

    protected List<Node> all(Predicate<Node> p) {
        List<Node> out = new ArrayList<>();
        collect(stage.getScene().getRoot(), p, out);
        return out;
    }

    private static void collect(Node n, Predicate<Node> p, List<Node> out) {
        if (p.test(n)) out.add(n);
        if (n instanceof Parent parent) {
            for (Node c : parent.getChildrenUnmodifiable()) collect(c, p, out);
        }
        if (n instanceof javafx.scene.control.ScrollPane sp && sp.getContent() != null) collect(sp.getContent(), p, out);
    }

    protected Optional<Labeled> text(String contains) {
        return all(n -> n instanceof Labeled l && l.getText() != null && l.getText().contains(contains) && seen(n))
                .stream().map(n -> (Labeled) n).findFirst();
    }

    protected boolean shows(String contains) { return text(contains).isPresent(); }

    protected ButtonBase button(String label) {
        return all(n -> n instanceof ButtonBase b && b.getText() != null && b.getText().trim().equalsIgnoreCase(label)
                && seen(b))
                .stream().map(n -> (ButtonBase) n).findFirst()
                .orElseThrow(() -> new AssertionError("no visible button '" + label + "'"));
    }

    protected void click(String label) {
        ButtonBase b = button(label);
        fx(b::fire);
    }

    protected List<TextInputControl> inputs() {
        return all(n -> n instanceof TextInputControl && seen(n)).stream().map(n -> (TextInputControl) n).toList();
    }

    protected TextInputControl inputWithPrompt(String prompt) {
        return inputs().stream().filter(t -> t.getPromptText() != null && t.getPromptText().toLowerCase().contains(prompt.toLowerCase()))
                .findFirst().orElseThrow(() -> new AssertionError("no input with prompt '" + prompt + "'; prompts="
                        + inputs().stream().map(TextInputControl::getPromptText).toList()));
    }

    protected void type(TextInputControl field, String value) { fx(() -> field.setText(value)); }

    /** Waits (up to 5 s) for background work that finishes with Platform.runLater. */
    protected void eventually(java.util.function.BooleanSupplier condition) {
        try {
            WaitForAsyncUtils.waitFor(5, java.util.concurrent.TimeUnit.SECONDS, () -> {
                WaitForAsyncUtils.waitForFxEvents();
                return condition.getAsBoolean();
            });
        } catch (java.util.concurrent.TimeoutException e) {
            throw new AssertionError("condition not met in time", e);
        }
    }

    protected String lastBody(String method, String pathPrefix) {
        var list = backend.sent(method, pathPrefix);
        if (list.isEmpty()) throw new AssertionError("no " + method + " " + pathPrefix + "; calls=" + backend.calls);
        return list.get(list.size() - 1).body();
    }

    /** Visible to the user: the node and every ancestor are visible. */
    protected static boolean seen(Node n) {
        for (Node x = n; x != null; x = x.getParent()) if (!x.isVisible()) return false;
        return true;
    }
}
