plugins {
    id("com.aether.java25") apply false
    id("com.aether.library") apply false
    id("com.aether.plugin") apply false
    id("com.aether.purity")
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

aetherPurity {
    forbiddenApiImportPrefixes.set(listOf("com.aether.minions.actor.", "com.aether.minions.runtime.", "com.aether.minions.storage."))
}
