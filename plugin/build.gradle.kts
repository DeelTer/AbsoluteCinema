plugins {
    id("java-library")
    id("xyz.jpenilla.run-paper") version "3.0.2"
    id("io.freefair.lombok") version "9.5.0"
    id("com.gradleup.shadow") version "9.4.1"
}

version = rootProject.property("mod_version") as String
group = rootProject.property("maven_group") as String
description = "Server side of AbsoluteCinema: screens, synced playback, media relay"

base {
    archivesName = "absolutecinema-paper"
}

java { toolchain.languageVersion = JavaLanguageVersion.of(25) }

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.2.build.+")
    compileOnly("io.github.miniplaceholders:miniplaceholders-api:3.2.0")
    compileOnly("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("com.github.ben-manes.caffeine:caffeine:3.2.4")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.tukaani:xz:1.10")

    testImplementation("io.papermc.paper:paper-api:26.2.build.+")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

sourceSets {
    main {
        java {
            // the protocol, the same source the mod is built with
            srcDir(rootProject.file("src/shared/java"))
        }
    }
}

tasks {
    compileJava { options.encoding = "UTF-8"; options.release = 25 }
    processResources {
        val props = mapOf("version" to version, "description" to project.description)
        inputs.properties(props)
        filteringCharset = "UTF-8"
        filesMatching("paper-plugin.yml") { expand(props) }
    }
    shadowJar {
        archiveClassifier.set("")
        destinationDirectory.set(rootProject.layout.buildDirectory.dir("libs"))
        relocate("com.github.benmanes.caffeine", "ru.deelter.libs.caffeine")
        relocate("com.zaxxer.hikari", "ru.deelter.libs.hikari")
        relocate("org.tukaani.xz", "ru.deelter.libs.xz")
    }
    build { dependsOn(shadowJar) }
    test { useJUnitPlatform() }
    jar { enabled = false }
    runServer { minecraftVersion("26.2"); jvmArgs("-Xms2G", "-Xmx2G") }
}

tasks.test {
    // network test: ./gradlew :plugin:test -Pnetwork --tests '*ImportIntegrationTest*'
    if (project.hasProperty("network")) {
        systemProperty("cinema.network", "true")
        project.findProperty("cinemaUrl")?.let { systemProperty("cinema.url", it) }
        project.findProperty("cinemaProxy")?.let { systemProperty("cinema.proxy", it) }
        project.findProperty("cinemaLive")?.let { systemProperty("cinema.live", it) }
        testLogging { showStandardStreams = true }
    }
}
