plugins {
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":aetherminions-api"))

    implementation(platform("com.aether:aether-bom:1.0.0-SNAPSHOT"))
    implementation("com.aether:aether-protection")
    implementation("com.aether:aether-config-core")
    implementation("com.aether:aether-config-yaml")
    implementation("com.aether:aether-config-paper")
    implementation("com.aether:aether-common")
    implementation("com.aether:aether-runtime")
    implementation("com.aether:aether-database")
    implementation("com.aether:aether-packet")
    implementation("com.aether:aether-hook")
    implementation("com.aether:aether-command")
    implementation("net.momirealms:sparrow-ui:beta.38")

    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    compileOnly("com.github.retrooper:packetevents-spigot:2.14.0")
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    testImplementation("com.github.retrooper:packetevents-spigot:2.14.0")
    testImplementation("me.clip:placeholderapi:2.11.6")
    testImplementation("io.netty:netty-buffer:4.1.115.Final")
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
}

tasks.named<ProcessResources>("processResources") {
    filteringCharset = "UTF-8"
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("AetherMinions")
    archiveClassifier.set("plain")
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName.set("AetherMinions")
    archiveClassifier.set("full")
    exclude("com/aetherminions/loader/**")
    exclude("META-INF/maven/**")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
    dependencies {
        exclude(dependency("org.yaml:snakeyaml"))
    }
    relocate("com.zaxxer.hikari", "com.aetherminions.libraries.hikari")
    relocate("com.aether", "com.aetherminions.libraries.aether")
    relocate("net.momirealms.sparrow.ui", "com.aetherminions.libraries.sparrow.ui")
}

val generateSlimResources = tasks.register("generateSlimResources") {
    val inputYml = file("src/main/resources/paper-plugin.yml")
    val outDir = layout.buildDirectory.dir("generated/slim-resources")
    val ver = project.version.toString()
    inputs.file(inputYml)
    inputs.property("version", ver)
    outputs.dir(outDir)
    doLast {
        val targetDir = outDir.get().asFile
        targetDir.mkdirs()
        val content = inputYml.readText(Charsets.UTF_8)
            .replace("\${version}", ver)
            .replace(
                "main: com.aetherminions.AetherMinionsPlugin",
                "main: com.aetherminions.AetherMinionsPlugin\nloader: com.aetherminions.loader.AetherMinionsLoader"
            )
        targetDir.resolve("paper-plugin.yml").writeText(content, Charsets.UTF_8)
    }
}

val slimShadowJar = tasks.register<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("slimShadowJar") {
    dependsOn(generateSlimResources, tasks.named("classes"))
    archiveBaseName.set("AetherMinions")
    archiveClassifier.set("slim")
    from(sourceSets.main.get().output) {
        exclude("paper-plugin.yml")
    }
    from(generateSlimResources)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    exclude("META-INF/maven/**")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
    dependencies {
        include(project(":aetherminions-api"))
        include(dependency("com.aether:.*"))
        exclude(dependency("org.yaml:snakeyaml"))
    }
    relocate("com.aether", "com.aetherminions.libraries.aether")
}

tasks.named("assemble") {
    dependsOn(tasks.named("shadowJar"), slimShadowJar)
}
