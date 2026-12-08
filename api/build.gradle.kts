dependencies {
    api(platform(libs.aether.bom))
    api(libs.aether.protection)
    api(libs.aether.runtime)
    api(libs.aether.item)
    api(libs.aether.text)
    compileOnlyApi(libs.paper.api)
    compileOnly(libs.aether.item)
    testImplementation(libs.paper.api)
}
