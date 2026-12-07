import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test

plugins {
}

allprojects {
    group = providers.gradleProperty("group").orElse("com.aether.minions").get()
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
                includeGroup("com.aether.chests")
            }
        }
    }
}

subprojects {
    apply(plugin = "java-library")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    dependencies {
        "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
        options.compilerArgs.addAll(listOf("-parameters", "-Xlint:unchecked", "-Xlint:deprecation"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        val sqliteTmp = layout.buildDirectory.dir("tmp/sqlite").get().asFile
        doFirst { sqliteTmp.mkdirs() }
        systemProperty("org.sqlite.tmpdir", sqliteTmp.absolutePath)
    }
}
