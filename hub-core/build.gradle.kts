import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Android ships org.json in the framework, so it is only on the classpath for the desktop runner and tests.
val desktopRuntime: Configuration by configurations.creating

dependencies {
    api("org.nanohttpd:nanohttpd-websocket:2.3.1")
    compileOnly("org.json:json:20240303")
    desktopRuntime("org.json:json:20240303")
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20240303")
}

application {
    mainClass.set("ai.chalkesahil.cliphub.core.DesktopHubKt")
}

tasks.named<JavaExec>("run") {
    classpath += desktopRuntime
    workingDir = rootProject.projectDir
}

tasks.test { useJUnitPlatform() }
