plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

val ktor = "3.0.3"

kotlin { jvmToolchain(21) }

application {
    mainClass.set("it.smartparking.backend.ApplicationKt")
}

dependencies {
    implementation(project(":shared"))

    implementation("io.ktor:ktor-server-core:$ktor")
    implementation("io.ktor:ktor-server-netty:$ktor")
    implementation("io.ktor:ktor-server-content-negotiation:$ktor")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktor")
    implementation("io.ktor:ktor-server-auth:$ktor")
    implementation("io.ktor:ktor-server-auth-jwt:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
    implementation("io.ktor:ktor-server-call-logging:$ktor")
    implementation("io.ktor:ktor-server-call-id:$ktor")
    implementation("io.ktor:ktor-server-rate-limit:$ktor")
    implementation("io.ktor:ktor-server-default-headers:$ktor")

    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    implementation("org.postgresql:postgresql:42.7.4")
    implementation("com.zaxxer:HikariCP:6.2.1")
    implementation("org.flywaydb:flyway-core:10.21.0")
    implementation("org.flywaydb:flyway-database-postgresql:10.21.0")
    implementation("ch.qos.logback:logback-classic:1.5.12")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:$ktor")
    testImplementation("io.ktor:ktor-client-content-negotiation:$ktor")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.test {
    // Database di test: PostgreSQL + PostGIS (in CI come servizio; in locale vedi docs/07-backend.md).
    environment("TEST_DATABASE_URL", System.getenv("TEST_DATABASE_URL") ?: "jdbc:postgresql://localhost:5432/smartparking_test")
    environment("TEST_DATABASE_USER", System.getenv("TEST_DATABASE_USER") ?: "smartparking")
    environment("TEST_DATABASE_PASSWORD", System.getenv("TEST_DATABASE_PASSWORD") ?: "smartparking")
}
