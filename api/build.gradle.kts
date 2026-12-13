plugins {
    id("com.aether.library")
}

dependencies {
    api(platform(libs.aether.bom))
    api(libs.aether.protection)
    api(libs.aether.runtime)
    api(libs.aether.item)
    api(libs.aether.text)
    api(libs.aether.hook)
    compileOnlyApi(libs.paper.api)
    testImplementation(libs.paper.api)
}
