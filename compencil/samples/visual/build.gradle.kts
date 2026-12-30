@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.gradle.api.tasks.Exec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compencil.compiler)
}

val isMacHost = System.getProperty("os.name").lowercase().contains("mac")

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        mainRun {
            mainClass.set("cn.enaium.cef.samples.compencil.visual.MainKt")
        }
    }

    listOf(
        macosArm64(),
        macosX64(),
        linuxX64(),
        linuxArm64(),
        mingwX64(),
    ).forEach { target ->
        target.binaries.executable {
            entryPoint = "cn.enaium.cef.samples.compencil.visual.main"
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            kotlin.srcDir(rootProject.file("samples-runtime/commonMain/kotlin"))
            dependencies {
                implementation(project(":compencil"))
                implementation(libs.compencil.runtime)
                implementation(libs.compencil.ui)
                implementation(libs.compencil.foundation)
                implementation(libs.compencil.material3)
                implementation(libs.compencil.graphics)
                implementation(libs.compencil.geometry)
            }
        }
        jvmMain.get().kotlin.srcDir("src/desktopMain/kotlin")
        jvmMain.get().kotlin.srcDir(rootProject.file("samples-runtime/jvmMain/kotlin"))
        jvmMain.dependencies {
            implementation(libs.compencil.platform.sdl)
            implementation(libs.compencil.thorvg)
            implementation(libs.kotlinx.coroutines.core)
        }
        val nativeMain by getting {
            kotlin.srcDir("src/desktopMain/kotlin")
            kotlin.srcDir(rootProject.file("samples-runtime/nativeMain/kotlin"))
            dependencies {
                implementation(libs.compencil.platform.sdl)
                implementation(libs.compencil.thorvg)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
    }
}

tasks.matching { it.name == "jvmRun" }.configureEach {
    dependsOn(":cef-kmp:prepareCefHost")
    if (this is JavaExec) {
        workingDir = projectDir
        if (isMacHost) jvmArgs("-XstartOnFirstThread")
    }
}

tasks.matching {
    it.name.startsWith("runDebugExecutable") || it.name.startsWith("runReleaseExecutable")
}.configureEach {
    dependsOn(":cef-kmp:prepareCefHost")
    if (this is Exec) {
        workingDir = projectDir
    }
}
