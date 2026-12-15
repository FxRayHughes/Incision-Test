pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenLocal()
        // 6.5 构建插件 3.x 依赖的 reflex analyser 仅发布在 TabooLib 仓库
        maven("https://repo.tabooproject.org/repository/releases")
    }
}

rootProject.name = "Incision-Test"

// 第二个插件必须独立构建，才能在服务端产生真实的第二套 TabooLib/Incision ClassLoader。
include("bridge-peer")
include("bridge-third")
