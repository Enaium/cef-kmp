import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.vanniktech.maven.publish)
    alias(libs.plugins.compencil.compiler)
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    macosArm64()
    macosX64()
    linuxX64()
    linuxArm64()
    mingwX64()

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            api(project(":cef-kmp"))
            implementation(libs.kotlinx.coroutines.core)
            api(libs.compencil.runtime)
            api(libs.compencil.ui)
            api(libs.compencil.graphics)
            api(libs.compencil.geometry)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

// Maven publication configured through the Vanniktech Maven Publish plugin.
mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("cn.enaium.cef", "compencil", project.version.toString())
    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Empty(),
            sourcesJar = SourcesJar.Sources(),
        ),
    )
    pom {
        name.set("compencil")
        description.set("Compencil CefBrowser component for cef-kmp")
    }
}
