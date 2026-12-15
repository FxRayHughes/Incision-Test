import io.izzel.taboolib.gradle.Basic
import io.izzel.taboolib.gradle.Bukkit
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    id("io.izzel.taboolib") version "3.0.3"
    kotlin("jvm") version "2.3.0"
}

group = "top.maplex.incisionthird"
version = "1.0.0"
val thirdFirst = providers.gradleProperty("thirdFirst").orElse("false").get().toBooleanStrict()

taboolib {
    description {
        name = "Incision-Bridge-Third"
        dependencies {
            // 只调整第三个插件的描述符。历史 peer JAR 原样部署，不重写其元数据。
            if (thirdFirst) name("Incision-Bridge-Peer").loadbefore(true)
            else name("Incision-Test").optional(true)
        }
    }
    env {
        install(Basic, Bukkit)
        install("incision")
        repoTabooLib = project.repositories.mavenLocal().url.toString()
        debug = true
    }
    version { taboolib = project.providers.gradleProperty("taboolibVersion").get() }
}

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://nexus.maplex.top/repository/maven-public/")
}

dependencies { compileOnly(kotlin("stdlib")) }
java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}
kotlin { compilerOptions { jvmTarget = JvmTarget.fromTarget("1.8") } }
tasks.withType<Jar>().configureEach { inputs.property("thirdFirst", thirdFirst) }
