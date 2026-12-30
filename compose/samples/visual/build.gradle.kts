@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        mainRun {
            mainClass.set("cn.enaium.cef.samples.compose.visual.MainKt")
        }
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(rootProject.file("samples-runtime/commonMain/kotlin"))
        }
        jvmMain {
            kotlin.srcDir(rootProject.file("samples-runtime/jvmMain/kotlin"))
            dependencies {
                implementation(project(":compose"))
                implementation(project(":cef-kmp"))
                implementation(compose.desktop.currentOs)
                implementation(compose.material3)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
    }
}

tasks.matching { it.name == "jvmRun" }.configureEach {
    dependsOn(":cef-kmp:prepareCefHost")
    if (this is JavaExec) {
        workingDir = projectDir
    }
}
