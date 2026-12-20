plugins {
    kotlin("jvm") version "2.2.21"
    kotlin("plugin.serialization") version "2.2.21"
    application
}

group = "jp.aoiro.keiri"
version = "1.1.0"

repositories { mavenCentral() }

val ktorVersion = "3.3.3"

dependencies {
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-netty-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation-jvm:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-status-pages-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-auth-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-call-logging-jvm:$ktorVersion")
    implementation("org.postgresql:postgresql:42.7.8")
    implementation("com.zaxxer:HikariCP:6.3.0")
    implementation("org.flywaydb:flyway-core:11.15.0")
    implementation("org.flywaydb:flyway-database-postgresql:11.15.0")
    implementation("ch.qos.logback:logback-classic:1.5.20")
    implementation("com.anthropic:anthropic-java:3.21.0")
    // 請求書の PDF（日本語フォントを埋め込む）
    implementation("org.apache.pdfbox:pdfbox:3.0.8")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host-jvm:$ktorVersion")
}

kotlin { jvmToolchain(21) }

application { mainClass.set("jp.aoiro.keiri.ApplicationKt") }

tasks.test {
    useJUnitPlatform()
    // PostgreSQL が必要な通しテストは integrationTest で実行する
    exclude("jp/aoiro/keiri/integration/**")
}

val integrationTest by tasks.registering(Test::class) {
    description = "PostgreSQL（TEST_DB_URL、既定 localhost:5432/keiri_test）を使う API の通しテスト"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    include("jp/aoiro/keiri/integration/**")
    shouldRunAfter(tasks.test)
}
