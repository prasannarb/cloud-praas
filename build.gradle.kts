import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.0.21"
    application
}

repositories { mavenCentral() }

dependencies {
    implementation("io.temporal:temporal-sdk:1.38.0")
    implementation("io.temporal:temporal-testing:1.38.0")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.13")
    testImplementation(kotlin("test"))
}

// Runs on any JDK 17 or newer.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

application { mainClass.set("praas.MainKt") }

tasks.test { useJUnitPlatform() }

tasks.named<JavaExec>("run") { workingDir = rootDir; jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx2g") }

/** Stages 2 to 4 on one machine: ten region folders, a Temporal workflow, fault injection. */
tasks.register<JavaExec>("release") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("praas.release.SimulateKt")
    workingDir = rootDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx3g")
}

/** Leave one family out on each provider. Pass the full AWS regional list as the first argument. */
tasks.register<JavaExec>("lofo") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("praas.LofoKt")
    workingDir = rootDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx6g")
}

/** Randomized mutation study of the release checks. The first argument is the number of seeds. */
tasks.register<JavaExec>("mutate") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("praas.release.MutateKt")
    workingDir = rootDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx3g")
}

/** Azure constrained-vCPU sizes: nominal against active vCPU count. */
tasks.register<JavaExec>("constrained") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("praas.ConstrainedKt")
    workingDir = rootDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx6g")
}

tasks.register<JavaExec>("bench") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("praas.release.BenchKt")
    workingDir = rootDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Xmx6g")
}
