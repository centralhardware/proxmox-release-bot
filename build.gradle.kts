plugins {
    kotlin("jvm") version "2.5.0"
    id("com.google.cloud.tools.jib") version "3.5.6"
}

repositories { maven("https://maven.centralhardware.me/public") }

dependencies {
    implementation("com.github.centralhardware:ktgbotapi-commons:9f24505bc9")
    implementation("dev.inmo:krontab:3.2.0")
    implementation("org.jetbrains.exposed:exposed-core:1.6.2")
    implementation("org.jetbrains.exposed:exposed-jdbc:1.6.2")
    implementation("org.jetbrains.exposed:exposed-java-time:1.6.2")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors = true }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

jib {
    from { image = "eclipse-temurin:25-jre" }
    to {
        val repo = System.getenv("GITHUB_REPOSITORY")?.lowercase() ?: "local/proxmox-release-bot"
        // only the commit tag: CI moves "latest" (what Coolify runs) after the tests passed
        image = "ghcr.io/$repo:sha-${System.getenv("GITHUB_SHA")?.take(7) ?: "dev"}"
    }
    container {
        mainClass = "proxmox.MainKt"
        environment = mapOf("DB_FILE" to "/data/bot.db")
        volumes = listOf("/data")
        // /health, served by ktgbotapi-commons
        ports = listOf("8081")
        jvmFlags = listOf("-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0")
        creationTime = "USE_CURRENT_TIMESTAMP"
    }
}
