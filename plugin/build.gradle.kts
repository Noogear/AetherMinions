dependencies {
    compileOnly(project(":api"))
    testImplementation(project(":api"))

    implementation(platform(libs.aether.bom))
    implementation(libs.aether.protection)
    implementation(libs.aether.config.core)
    implementation(libs.aether.config.yaml)
    implementation(libs.aether.config.paper)
    implementation(libs.aether.common)
    implementation(libs.aether.loop)
    implementation(libs.aether.runtime)
    implementation(libs.aether.database)
    annotationProcessor("com.aether:aether-database-apt:${libs.versions.aetherLib.get()}")
    compileOnly("com.zaxxer:HikariCP") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    implementation(libs.aether.packet)
    implementation(libs.aether.hook)
    implementation(libs.aether.item)
    implementation(libs.aether.gui)
    implementation(libs.aether.command)
    implementation(libs.aether.math)

    compileOnly(libs.aether.economy)
    testImplementation(libs.aether.economy)
    compileOnly(libs.aether.chests.api)
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)
    compileOnly(libs.caffeine)

    testImplementation(libs.paper.api)
    testImplementation(libs.caffeine)
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation(libs.packetevents.spigot)
    testImplementation("io.netty:netty-buffer:4.2.16.Final")
    testRuntimeOnly("com.zaxxer:HikariCP:6.2.1")
    testImplementation(libs.sqlite.jdbc)
}


extra["aetherPluginName"] = "AetherMinions"
extra["aetherPluginProjects"] = listOf(":api")

val convention = listOf(
    rootProject.file(".ci-aetherlib/gradle/aether-plugin-convention.gradle"),
    rootProject.projectDir.resolve("../AetherLib/gradle/aether-plugin-convention.gradle"),
    file(System.getProperty("user.home")).resolve(".m2/repository/com/aether/aether-bom/${libs.versions.aetherLib.get()}/aether-plugin-convention.gradle")
).first { it.isFile }
apply(from = convention)
