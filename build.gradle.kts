plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktor)
    alias(libs.plugins.shadow)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kotlin.serialization)
}

group = "no.nav.syfo"
version = "0.0.1"

repositories {
    mavenCentral()
    maven(url = "https://packages.confluent.io/maven/")
    maven(url = "https://github-package-registry-mirror.gc.nav.no/cached/maven-release")
}

dependencies {
    implementation(platform(libs.netty.bom))

    // Temporary security floors for transitive Jackson dependencies; remove when
    // ktor and logstash-logback-encoder request patched versions.
    implementation(platform(libs.jackson.bom))
    implementation(platform(libs.tools.jackson.bom))

    constraints {
        // The BOM platforms above already resolve patched versions, but GitHub's dependency graph
        // reports the requested transitive versions and ignores platform() constraints, so the
        // Dependabot alerts stay open without these explicit floors.
        //
        // tools.jackson.core 3.0.1 comes in via logstash-logback-encoder 9.0; no patched encoder
        // release exists yet. Same approach as navikt/syfo-budstikka#345.
        implementation(libs.tools.jackson.databind) {
            because("CVE-2026-91776 (GHSA-wv8q-qhhj-9h54)")
        }
        implementation(libs.tools.jackson.core) {
            because("CVE-2026-89407 (GHSA-2m67-wjpj-xhg9)")
        }
        // Same CVE on the Jackson 2 line pulled in by ktor-serialization-jackson.
        implementation(libs.jackson.databind) {
            because("CVE-2026-91776 (GHSA-wv8q-qhhj-9h54)")
        }
        implementation(libs.lz4.java) {
            because("GHSA-mcr4-qmvw-px4g, GHSA-gm45-99xc-r7wv, GHSA-343h-94h5-c4wr, GHSA-48mj-8f7c-7qfm")
        }
        implementation(libs.snappy.java) {
            because("GHSA-gwq9-9ffj-mvrv, GHSA-q233-g92q-qxp6, GHSA-xqrx-qh46-34m7")
        }
        implementation(libs.handlebars) {
            because("GHSA-r4gv-qr8j-p3pg")
        }
    }

    implementation("io.ktor:ktor-server-core")
    implementation("io.ktor:ktor-server-auth")
    implementation("io.ktor:ktor-server-auth-jwt")
    implementation("io.ktor:ktor-server-csrf")
    implementation("io.ktor:ktor-server-request-validation")
    implementation("io.ktor:ktor-server-resources")
    implementation("io.ktor:ktor-server-host-common")
    implementation("io.ktor:ktor-server-status-pages")
    implementation("io.ktor:ktor-server-cors")
    implementation("io.ktor:ktor-server-call-logging")
    implementation("io.ktor:ktor-server-call-id")
    implementation("io.ktor:ktor-server-content-negotiation")
    implementation("io.ktor:ktor-client-core")
    implementation("io.ktor:ktor-client-content-negotiation")
    implementation("io.ktor:ktor-client-apache5-jvm")
    implementation("io.ktor:ktor-serialization-jackson")
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jackson.datatype.jsr310)
    implementation(libs.koin.ktor)
    implementation(libs.koin.logger.slf4j)
    implementation("io.ktor:ktor-server-netty")
    implementation(libs.logback.classic)
    implementation(libs.logstash.logback.encoder)
    implementation("io.ktor:ktor-server-swagger")
    implementation("io.ktor:ktor-server-openapi")
    implementation("io.ktor:ktor-server-config-yaml")
    implementation(libs.kafka.clients)
    implementation(libs.kafka) {
        exclude(group = "log4j")
    }
    implementation(libs.budstikka.kontrakt)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.slf4j)

    testImplementation("io.ktor:ktor-server-test-host")

    // Metrics and Prometheus
    implementation(libs.ktor.server.metrics.micrometer)
    implementation(libs.micrometer.registry.prometheus)

    // Database
    implementation(libs.postgresql)
    implementation(libs.hikaricp)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation(libs.flyway.database.postgresql)

    // Caching
    implementation(libs.valkey.java)

    // Faker
    implementation(libs.datafaker)

    // Testing
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotest.property)
    testImplementation(libs.kotest.assertions.ktor)
    testImplementation(libs.mockk)
    testImplementation(libs.koin.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotest.extensions.koin)
    testImplementation(libs.wiremock)
    testImplementation(libs.testcontainers)
    testImplementation(libs.testcontainers.kafka)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.exposed.migration.core)
    testImplementation(libs.exposed.migration.jdbc)
}

application {
    mainClass.set("no.nav.syfo.AppKt")
}

kotlin {
    jvmToolchain(25)
}

tasks {
    jar {
        manifest.attributes["Main-Class"] = "no.nav.syfo.AppKt"
    }

    register("printVersion") {
        doLast {
            println(project.version)
        }
    }

    shadowJar {
        filesMatching("META-INF/services/**") {
            duplicatesStrategy = DuplicatesStrategy.WARN
        }
        mergeServiceFiles()
        archiveFileName.set("app.jar")
        archiveClassifier.set("")
        archiveVersion.set("")
    }

    test {
        useJUnitPlatform()
    }
    named("check") {
        dependsOn("ktlintCheck")
    }
}
