import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.vanniktech.maven.publish)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":cef-kmp"))
            api(compose.runtime)
            api(compose.foundation)
            api(compose.ui)
        }
        jvmMain.dependencies {
            // `desktop` is the platform-neutral Compose Desktop umbrella artifact; the
            // consuming application supplies the platform-specific `currentOs` runtime.
            implementation(compose.desktop.common)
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
    coordinates("cn.enaium.cef", "compose", project.version.toString())
    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Empty(),
            sourcesJar = SourcesJar.Sources(),
        ),
    )
    pom {
        name.set("compose")
        description.set("Compose Multiplatform CefBrowser component for cef-kmp")
    }
}
