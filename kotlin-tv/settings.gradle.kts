pluginManagement {
    repositories {
        // GitHub Actions 共享出口常被 Maven Central 限流，先走公共镜像再回退官方源。
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 镜像未收录的构件继续从官方源获取，避免影响既有依赖解析。
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
    }
}

rootProject.name = "HongguoTVNative"

include(":core", ":app")
