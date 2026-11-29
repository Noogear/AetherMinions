import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.gradleup.shadow") version "9.4.1" apply false
}

allprojects {
    group = providers.gradleProperty("group").orElse("com.aetherminions").get()
    version = providers.gradleProperty("version").orElse("1.0.0").get()

    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://repo.codemc.io/repository/maven-releases/")
        maven("https://repo.momirealms.net/snapshots")
        maven("https://repo.extendedclip.com/releases/")
        mavenLocal {
            content {
                includeGroup("com.aether")
            }
        }
        val customM2 = file("C:/Users/UROR/.m2/repository")
        if (customM2.exists()) {
            maven {
                url = customM2.toURI()
                content {
                    includeGroup("com.aether")
                }
            }
        }
    }
}

subprojects {
    apply(plugin = "java-library")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    dependencies {
        "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(21)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}
