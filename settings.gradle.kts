pluginManagement {
    repositories {
        google()
        // Aliyun mirrors first: repo.maven.apache.org / plugins.gradle.org
        // rate-limit this sandbox's shared egress IP (HTTP 429).
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Aliyun mirrors first for the public repo: repo.maven.apache.org
        // rate-limits this sandbox's shared egress IP (HTTP 429).
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        mavenCentral()
    }
}

rootProject.name = "DhakaFlixTV"
include(":app")
