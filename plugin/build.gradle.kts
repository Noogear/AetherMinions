plugins {
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":api"))

    implementation(platform(libs.aether.bom))
    implementation(libs.aether.protection)
    implementation(libs.aether.config.core)
    implementation(libs.aether.config.yaml)
    implementation(libs.aether.config.paper)
    implementation(libs.aether.common)
    implementation(libs.aether.loop)
    implementation(libs.aether.runtime)
    implementation(libs.aether.database)
    implementation("com.zaxxer:HikariCP") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    implementation(libs.aether.packet)
    implementation(libs.aether.hook)
    implementation(libs.aether.item)
    implementation(libs.aether.gui)
    implementation(libs.aether.command)
    implementation(libs.aether.math)

    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation(libs.paper.api)
    testImplementation(libs.packetevents.spigot)
    testImplementation("me.clip:placeholderapi:2.11.6")
    testImplementation("io.netty:netty-buffer:4.1.115.Final")
    testImplementation(libs.sqlite.jdbc)
}

tasks.named<ProcessResources>("processResources") {
    filteringCharset = "UTF-8"
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}

extra["aetherPluginName"] = "AetherMinions"
extra["aetherRelocatePrefix"] = "com.aether.minions"
extra["aetherMainClass"] = "com.aether.minions.AetherMinionsPlugin"
extra["aetherLoaderClass"] = "com.aether.minions.loader.AetherMinionsLoader"
extra["aetherLoaderExclude"] = "com/aether/minions/loader/**"
extra["aetherRelocatePackages"] = listOf("protection", "config", "common", "loop", "runtime", "database", "packet", "hook", "item", "gui", "command", "math")
extra["aetherIncludeSparrow"] = true
extra["aetherSlimProjects"] = listOf(":api")

val dualPackagingScript = listOf(
    rootProject.projectDir.resolve(".ci-aetherlib/gradle/aether-dual-packaging.gradle"),
    rootProject.projectDir.parentFile.resolve("AetherLib/gradle/aether-dual-packaging.gradle"),
    file(System.getProperty("user.home")).resolve(".m2/repository/com/aether/aether-bom/1.0.0-SNAPSHOT/aether-dual-packaging.gradle")
).firstOrNull { it.exists() }
    ?: error("Cannot locate aether-dual-packaging.gradle in .ci-aetherlib, ../AetherLib, or mavenLocal")
apply(from = dualPackagingScript)
