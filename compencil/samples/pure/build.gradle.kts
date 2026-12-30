@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.gradle.api.tasks.Exec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        mainRun {
            mainClass.set("cn.enaium.cef.samples.compencil.pure.MainKt")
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
            entryPoint = "cn.enaium.cef.samples.compencil.pure.main"
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            kotlin.srcDir(rootProject.file("samples-runtime/commonMain/kotlin"))
            dependencies {
                implementation(project(":cef-kmp"))
            }
        }
        jvmMain {
            kotlin.srcDir(rootProject.file("samples-runtime/jvmMain/kotlin"))
        }
        val nativeMain by getting {
            kotlin.srcDir(rootProject.file("samples-runtime/nativeMain/kotlin"))
        }
    }
}

tasks.matching { it.name == "jvmRun" }.configureEach {
    dependsOn(":cef-kmp:prepareCefHost")
    if (this is JavaExec) {
        workingDir = projectDir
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
