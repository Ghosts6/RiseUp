plugins {
    java
    application
    id("org.openjfx.javafxplugin")
    id("io.spring.dependency-management")
}

application {
    mainClass.set("com.riseup.gui.RiseUpApp")
}

javafx {
    version = "21.0.6"
    modules = listOf("javafx.controls", "javafx.fxml", "javafx.graphics")
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:3.4.5")
    }
}

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.java-websocket:Java-WebSocket:1.5.7")

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.testfx:testfx-junit5:4.0.18")
    testRuntimeOnly("org.testfx:openjfx-monocle:21.0.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // AgentChatStore persists under ~/.riseup; keep tests away from the real user's chat history
    systemProperty("user.home", layout.buildDirectory.dir("test-home").get().asFile.absolutePath)
    // Headless JavaFX (TestFX + Monocle): no window appears and no display is needed (CI-safe)
    systemProperty("testfx.robot", "glass")
    systemProperty("testfx.headless", "true")
    systemProperty("glass.platform", "Monocle")
    systemProperty("monocle.platform", "Headless")
    systemProperty("prism.order", "sw")
    systemProperty("prism.text", "t2k")
    systemProperty("java.awt.headless", "true")
    // a modal dialog in a headless run would block forever; fail the test instead
    systemProperty("junit.jupiter.execution.timeout.default", "30s")
}
