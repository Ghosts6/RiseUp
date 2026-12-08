plugins {
    id("org.springframework.boot")
    id("io.spring.dependency-management")
    java
}

// OpenTelemetry for the KUMA evaluation session (same SDK version as the course template).
extra["opentelemetry.version"] = "1.68.0"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("org.apache.commons:commons-lang3:3.17.0")
    implementation("com.anthropic:anthropic-java:2.34.0")
    implementation("io.opentelemetry:opentelemetry-sdk")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp") {
        exclude(group = "io.opentelemetry", module = "opentelemetry-exporter-sender-okhttp")
    }
    implementation("io.opentelemetry:opentelemetry-exporter-sender-jdk")

    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("net.jqwik:jqwik:1.9.1")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveBaseName.set("riseup-backend")
}

// KUMA evaluation JAR: `java -jar my-agent.jar --eval-session` (see kuma/README.md).
val evalJar by tasks.registering(org.springframework.boot.gradle.tasks.bundling.BootJar::class) {
    group = "build"
    description = "Builds the runnable KUMA evaluation JAR (build/libs/my-agent.jar)."
    mainClass.set("com.riseup.eval.EvalMain")
    archiveFileName.set("my-agent.jar")
    targetJavaVersion.set(JavaVersion.VERSION_23)
    classpath(sourceSets.main.get().runtimeClasspath)
}

// Local runs read backend/.env (Docker Compose loads it via env_file). Real env vars win.
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    val envFile = file(".env")
    if (envFile.exists()) {
        envFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .forEach { line ->
                val key = line.substringBefore("=").trim()
                val value = line.substringAfter("=").trim().removeSurrounding("\"")
                if (System.getenv(key) == null) {
                    environment(key, value)
                }
            }
    }
}
