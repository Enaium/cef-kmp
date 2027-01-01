plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.compencil.compiler) apply false
    alias(libs.plugins.vanniktech.maven.publish) apply false
}

allprojects {
    group = "cn.enaium.cef"
    // <wrapper release>-fixed.<pinned CEF release>
    version = "1.0.1-fixed.158.0.7"
}

// Maven publishing is configured in :cef-kmp, :compose and :compencil with the
// Vanniktech Maven Publish plugin (com.vanniktech.maven.publish).
// Publish directly to the local Maven repository with: ./gradlew publishToMavenLocal
