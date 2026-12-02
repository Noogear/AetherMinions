dependencies {
    api(libs.aether.protection)
    api(libs.aether.runtime)
    api(libs.aether.gui)
    api(libs.aether.hook)
    compileOnlyApi("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
}
