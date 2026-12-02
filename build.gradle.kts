
val dataFakerVersion = "2.7.0"
val budstikkaContractVersion = "0.7.0"
val exposedVersion = "1.5.0"
val flywayVersion = "13.13.0"
val hikariVersion = "7.1.0"
val kafkaVersion = "4.4.0"
val koinVersion = "4.2.2"
val kotestExtensionsVersion = "2.0.0"
val kotestVersion = "6.2.7"
val ktorVersion = "3.6.0"
val logbackVersion = "1.6.8"
val logstashEncoderVersion = "9.0"
val micrometerVersion = "1.18.0"
val nettyVersion = "4.2.18.Final"
val mockkVersion = "1.14.11"
val postgresVersion = "42.7.15"
val testcontainersVersion = "1.21.4"
val valkeyVersion = "5.5.0"
val coroutinesVersion = "1.11.0"
val jacksonBomVersion = "2.22.4"
val toolsJacksonBomVersion = "3.3.0"

plugins {
    kotlin("jvm") version "2.4.20"
    id("io.ktor.plugin") version "3.6.1"
    id("com.gradleup.shadow") version "9.6.1"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21"
}

group = "no.nav.syfo"
version = "0.0.1"

repositories {
    mavenCentral()
    maven(url = "https://packages.confluent.io/maven/")
    maven(url = "https://github-package-registry-mirror.gc.nav.no/cached/maven-release")
}

dependencies {
    implementation(platform("io.netty:netty-bom:$nettyVersion"))

    // Temporary security floors for transitive Jackson dependencies; remove when
    // ktor and logstash-logback-encoder request patched versions.
    implementation(platform("com.fasterxml.jackson:jackson-bom:$jacksonBomVersion"))
    implementation(platform("tools.jackson:jackson-bom:$toolsJacksonBomVersion"))

    constraints {
        // The BOM platforms above already resolve patched versions, but GitHub's dependency graph
        // reports the requested transitive versions and ignores platform() constraints, so the
        // Dependabot alerts stay open without these explicit floors.
        //
        // tools.jackson.core 3.0.1 comes in via logstash-logback-encoder 9.0; no patched encoder
        // release exists yet. Same approach as navikt/syfo-budstikka#345.
        implementation("tools.jackson.core:jackson-databind:$toolsJacksonBomVersion") {
            because("CVE-2026-91776 (GHSA-wv8q-qhhj-9h54)")
        }
        implementation("tools.jackson.core:jackson-core:$toolsJacksonBomVersion") {
            because("CVE-2026-89407 (GHSA-2m67-wjpj-xhg9)")
        }
        // Same CVE on the Jackson 2 line pulled in by ktor-serialization-jackson.
        implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonBomVersion") {
            because("CVE-2026-91776 (GHSA-wv8q-qhhj-9h54)")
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
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:$jacksonBomVersion")
    implementation("io.insert-koin:koin-ktor:$koinVersion")
    implementation("io.insert-koin:koin-logger-slf4j:$koinVersion")
    implementation("io.ktor:ktor-server-netty")
    implementation("ch.qos.logback:logback-classic:$logbackVersion")
    implementation("net.logstash.logback:logstash-logback-encoder:$logstashEncoderVersion")
    implementation("io.ktor:ktor-server-swagger")
    implementation("io.ktor:ktor-server-openapi")
    implementation("io.ktor:ktor-server-config-yaml")
    implementation("org.apache.kafka:kafka-clients:$kafkaVersion")
    implementation("org.apache.kafka:kafka_2.13:$kafkaVersion") {
        exclude(group = "log4j")
    }
    implementation("no.nav.syfo:budstikka-kontrakt:$budstikkaContractVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:$coroutinesVersion")

    testImplementation("io.ktor:ktor-server-test-host")

    // Metrics and Prometheus
    implementation("io.ktor:ktor-server-metrics-micrometer:$ktorVersion")
    implementation("io.micrometer:micrometer-registry-prometheus:$micrometerVersion")

    // Database
    implementation("org.postgresql:postgresql:$postgresVersion")
    implementation("com.zaxxer:HikariCP:$hikariVersion")
    implementation("org.jetbrains.exposed:exposed-core:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-json:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-java-time:$exposedVersion")
    implementation("org.flywaydb:flyway-database-postgresql:$flywayVersion")

    // Caching
    implementation("io.valkey:valkey-java:$valkeyVersion")

    // Faker
    implementation("net.datafaker:datafaker:$dataFakerVersion")

    // Testing
    testImplementation("io.kotest:kotest-runner-junit5:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core:$kotestVersion")
    testImplementation("io.kotest:kotest-property:$kotestVersion")
    testImplementation("io.kotest.extensions:kotest-assertions-ktor:$kotestExtensionsVersion")
    testImplementation("io.mockk:mockk:$mockkVersion")
    testImplementation("io.insert-koin:koin-test:$koinVersion")
    testImplementation("io.ktor:ktor-client-mock:$ktorVersion")
    testImplementation("io.kotest.extensions:kotest-extensions-koin:1.3.0")
    testImplementation("org.wiremock:wiremock:3.13.2")
    testImplementation("org.testcontainers:testcontainers:$testcontainersVersion")
    testImplementation("org.testcontainers:kafka:$testcontainersVersion")
    testImplementation("org.testcontainers:postgresql:$testcontainersVersion")
    testImplementation("org.jetbrains.exposed:exposed-migration-core:$exposedVersion")
    testImplementation("org.jetbrains.exposed:exposed-migration-jdbc:$exposedVersion")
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
