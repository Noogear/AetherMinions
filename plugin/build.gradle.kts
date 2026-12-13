plugins {
    id("com.aether.plugin")
}

dependencies {
    compileOnly(libs.aether.kernel)
    testImplementation(libs.aether.kernel)
    compileOnly(project(":api"))
    testImplementation(project(":api"))

    compileOnly(platform(libs.aether.bom))
    testImplementation(platform(libs.aether.bom))
    compileOnly(libs.aether.protection)
    testImplementation(libs.aether.protection)
    compileOnly(libs.aether.config)
    testImplementation(libs.aether.config)
    compileOnly(libs.aether.runtime)
    testImplementation(libs.aether.runtime)
    compileOnly(libs.aether.database)
    testImplementation(libs.aether.database)
    annotationProcessor(libs.aether.database.apt)
    compileOnly(libs.hikaricp) { exclude(group = "org.slf4j", module = "slf4j-api") }
    compileOnly(libs.aether.packet)
    testImplementation(libs.aether.packet)
    compileOnly(libs.aether.text)
    testImplementation(libs.aether.text)
    compileOnly(libs.aether.item)
    testImplementation(libs.aether.item)
    compileOnly(libs.aether.gui)
    testImplementation(libs.aether.gui)
    compileOnly(libs.aether.command)
    testImplementation(libs.aether.command)
    compileOnly(libs.aether.math)
    testImplementation(libs.aether.math)

    compileOnly(libs.aether.economy)
    testImplementation(libs.aether.economy)
    compileOnly(libs.aether.chests.api)
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
    compileOnly(libs.caffeine)

    testImplementation(libs.paper.api)
    testImplementation(libs.caffeine)
    testImplementation(libs.mockito.core)
    testImplementation(libs.packetevents.spigot)
    testImplementation(libs.netty.buffer)
    testRuntimeOnly(libs.hikaricp)
    testImplementation(libs.sqlite.jdbc)
}

aetherPlugin {
    pluginName.set("AetherMinions")
    bundleProjects.set(listOf(":api"))
}
