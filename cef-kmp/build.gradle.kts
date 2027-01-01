import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.vanniktech.maven.publish)
}

val cefVersion = "158.0.7+g8900448+chromium-158.0.8127.108"

// Minimal distributions from https://cef-builds.spotifycdn.com/index.json.
// The sha1 values pin the exact archives CEF publishes for this release.
data class CefArchive(val file: String, val sha1: String)

val cefArchives = mapOf(
    "macosarm64" to CefArchive(
        "cef_binary_${cefVersion}_macosarm64_minimal.tar.bz2",
        "065a3f6ef3b792f634a000043e66904435a40b9f",
    ),
    "macosx64" to CefArchive(
        "cef_binary_${cefVersion}_macosx64_minimal.tar.bz2",
        "7bbdda4e68b311ad5b62aa163b64e3afbfd870c1",
    ),
    "linux64" to CefArchive(
        "cef_binary_${cefVersion}_linux64_minimal.tar.bz2",
        "8254a68ce46a6eff19c76ad964dcab5f5d50b02d",
    ),
    "linuxarm64" to CefArchive(
        "cef_binary_${cefVersion}_linuxarm64_minimal.tar.bz2",
        "3631929f252895b585ed044fa4c3ee26d1d6727d",
    ),
    "windows64" to CefArchive(
        "cef_binary_${cefVersion}_windows64_minimal.tar.bz2",
        "2b5634cb982bdac9463a161e009240fcb2601726",
    ),
)

fun cefPlatform(targetName: String): String = when (targetName) {
    "macosArm64" -> "macosarm64"
    "macosX64" -> "macosx64"
    "linuxX64" -> "linux64"
    "linuxArm64" -> "linuxarm64"
    "mingwX64" -> "windows64"
    else -> error("Unsupported CEF target: $targetName")
}

fun cefDistDir(platform: String): File =
    layout.buildDirectory.dir("cef/$platform/dist").get().asFile

fun sha1(file: File): String {
    val digest = MessageDigest.getInstance("SHA-1")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun download(url: String, target: File) {
    val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
    val temp = File(target.parentFile, target.name + ".part")
    temp.delete()
    val request = HttpRequest.newBuilder(URI.create(url)).GET().build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
    check(response.statusCode() == 200) { "Download failed ($url): HTTP ${response.statusCode()}" }
    response.body().use { input ->
        temp.outputStream().use { output -> input.copyTo(output) }
    }
    check(temp.renameTo(target)) { "Could not move $temp to $target" }
}

fun findTool(vararg names: String): String? {
    val extraDirs = listOf(
        "/opt/homebrew/bin",
        "/usr/local/bin",
        "/usr/bin",
        "C:\\msys64\\ucrt64\\bin",
        "C:\\mingw64\\bin",
    )
    val pathDirs = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
    for (name in names) {
        if (File(name).isAbsolute && File(name).canExecute()) return name
        for (dir in pathDirs + extraDirs) {
            val exe = File(dir, name)
            if (exe.isFile && exe.canExecute()) return exe.absolutePath
        }
    }
    return null
}

val extractCefTasks = cefArchives.mapValues { (platform, archive) ->
    val workDir = layout.buildDirectory.dir("cef/$platform").get().asFile
    val downloadsDir = layout.buildDirectory.dir("cef/downloads").get().asFile
    val distDir = cefDistDir(platform)
    val archiveFile = File(downloadsDir, archive.file)
    tasks.register("extractCef${platform.replaceFirstChar { it.uppercase() }}") {
        group = "cef"
        description = "Downloads the CEF $cefVersion minimal distribution for $platform and extracts it."
        outputs.dir(distDir)
        outputs.upToDateWhen {
            File(distDir, "include").isDirectory && File(distDir, "Release").isDirectory
        }
        doLast {
            if (File(distDir, "include").isDirectory && File(distDir, "Release").isDirectory) return@doLast
            downloadsDir.mkdirs()
            if (!archiveFile.isFile || sha1(archiveFile) != archive.sha1) {
                logger.lifecycle("Downloading ${archive.file}")
                var lastError: Throwable? = null
                var downloaded = false
                for (attempt in 1..3) {
                    try {
                        download("https://cef-builds.spotifycdn.com/${archive.file}", archiveFile)
                        downloaded = sha1(archiveFile) == archive.sha1
                        if (downloaded) break
                        lastError = IllegalStateException("sha1 mismatch for ${archive.file}")
                    } catch (error: Throwable) {
                        lastError = error
                    }
                }
                check(downloaded) { "Failed to download ${archive.file}: ${lastError?.message}" }
            }
            check(sha1(archiveFile) == archive.sha1) { "sha1 mismatch for ${archiveFile.absolutePath}" }
            val staging = File(workDir, "staging")
            staging.deleteRecursively()
            staging.mkdirs()
            val tar = findTool("tar")
                ?: error("A tar implementation supporting bzip2 is required to extract CEF archives")
            val process = ProcessBuilder(
                tar, "-xjf", archiveFile.absolutePath,
                "-C", staging.absolutePath,
                "--strip-components=1",
            ).inheritIO().start()
            check(process.waitFor() == 0) { "tar failed for ${archiveFile.absolutePath}" }
            distDir.deleteRecursively()
            distDir.parentFile.mkdirs()
            check(staging.renameTo(distDir)) { "Could not move ${staging.absolutePath} to $distDir" }
        }
    }
}

// CEF 158 loads icudtl.dat, the .pak files and locales from the directory
// containing libcef (Release/) rather than honoring resources_dir_path, so
// stage the minimal distribution's Resources/ contents beside the library for
// Windows and Linux. The raw distribution remains untouched for macOS.
val cefResourceStagingPlatforms = setOf("windows64", "linux64", "linuxarm64")
val stageCefResourcesTasks = cefArchives.keys
    .filter { it in cefResourceStagingPlatforms }
    .associateWith { platform ->
        val distDir = cefDistDir(platform)
        val resourcesDir = File(distDir, "Resources")
        val releaseDir = File(distDir, "Release")
        val marker = File(distDir, ".cef-kmp-resources-staged")
        tasks.register("stageCefResources${platform.replaceFirstChar { it.uppercase() }}") {
            group = "cef"
            description = "Stages CEF $platform runtime resources beside libcef for CEF 158."
            dependsOn(extractCefTasks.getValue(platform))
            inputs.files(project.fileTree(resourcesDir))
            outputs.file(marker)
            doLast {
                check(resourcesDir.isDirectory) { "CEF Resources directory not found: ${resourcesDir.absolutePath}" }
                check(releaseDir.isDirectory) { "CEF Release directory not found: ${releaseDir.absolutePath}" }
                resourcesDir.copyRecursively(releaseDir, overwrite = true)
                marker.writeText("staged\n")
            }
        }
    }

fun helperCompiler(platform: String): List<String>? {
    val os = System.getProperty("os.name").lowercase()
    return when (platform) {
        "macosarm64" -> if (os.contains("mac")) {
            findTool("clang")?.let { listOf(it, "-arch", "arm64") }
        } else null
        "macosx64" -> if (os.contains("mac")) {
            findTool("clang")?.let { listOf(it, "-arch", "x86_64") }
        } else null
        "windows64" -> findTool("x86_64-w64-mingw32-gcc")?.let { listOf(it) }
        "linux64" -> if (os.contains("linux")) {
            findTool("gcc", "cc", "clang")?.let { listOf(it) }
                ?: findTool("x86_64-linux-gnu-gcc")?.let { listOf(it) }
        } else findTool("x86_64-linux-gnu-gcc")?.let { listOf(it) }
        "linuxarm64" -> if (os.contains("linux") && System.getProperty("os.arch").contains("aarch64")) {
            findTool("gcc", "cc", "clang")?.let { listOf(it) }
        } else findTool("aarch64-linux-gnu-gcc")?.let { listOf(it) }
        else -> null
    }
}

val helperSource = project.file("helper/cef_helper.c")

val buildHelperTasks = cefArchives.keys.associateWith { platform ->
    val distDir = cefDistDir(platform)
    val helperFile = File(distDir, if (platform == "windows64") "cef_helper.exe" else "cef_helper")
    val compiler = helperCompiler(platform)
    tasks.register("buildCefHelper${platform.replaceFirstChar { it.uppercase() }}") {
        group = "cef"
        description = "Builds the CEF subprocess helper executable for $platform."
        dependsOn(extractCefTasks.getValue(platform))
        onlyIf {
            if (compiler == null) {
                logger.lifecycle("Skipping CEF helper build for $platform: no compatible C compiler found")
            }
            compiler != null
        }
        inputs.file(helperSource)
        outputs.file(helperFile)
        doFirst {
            val command = buildList {
                addAll(compiler!!)
                add("-O2")
                add("-o")
                add(helperFile.absolutePath)
                add(helperSource.absolutePath)
                if (platform != "windows64") add("-ldl")
            }
            logger.lifecycle("Building CEF helper for $platform: ${command.joinToString(" ")}")
            val process = ProcessBuilder(command).inheritIO().start()
            check(process.waitFor() == 0) { "CEF helper build failed for $platform" }
        }
    }
}

val prepareCefTasks = cefArchives.keys.associateWith { platform ->
    tasks.register("prepareCef${platform.replaceFirstChar { it.uppercase() }}") {
        group = "cef"
        description = "Extracts CEF $cefVersion, stages runtime resources, and builds the subprocess helper for $platform."
        dependsOn(extractCefTasks.getValue(platform), buildHelperTasks.getValue(platform))
        stageCefResourcesTasks[platform]?.let { dependsOn(it) }
    }
}

data class LoaderToolchain(val compiler: List<String>, val archiver: String)

fun nativeLoaderToolchain(platform: String): LoaderToolchain? {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return when (platform) {
        "macosarm64" -> if (os.contains("mac")) {
            findTool("clang")?.let { LoaderToolchain(listOf(it, "-arch", "arm64"), findTool("ar") ?: "/usr/bin/ar") }
        } else null
        "macosx64" -> if (os.contains("mac")) {
            findTool("clang")?.let { LoaderToolchain(listOf(it, "-arch", "x86_64"), findTool("ar") ?: "/usr/bin/ar") }
        } else null
        "windows64" -> findTool("x86_64-w64-mingw32-gcc")?.let { compiler ->
            LoaderToolchain(listOf(compiler), findTool("x86_64-w64-mingw32-ar") ?: "ar")
        }
        "linux64" -> if (os.contains("linux") && (arch == "x86_64" || arch == "amd64")) {
            findTool("gcc", "cc", "clang")?.let { LoaderToolchain(listOf(it), findTool("ar") ?: "ar") }
        } else findTool("x86_64-linux-gnu-gcc")?.let { compiler ->
            LoaderToolchain(listOf(compiler), findTool("x86_64-linux-gnu-ar") ?: "ar")
        }
        "linuxarm64" -> if (os.contains("linux") && (arch == "aarch64" || arch == "arm64")) {
            findTool("gcc", "cc", "clang")?.let { LoaderToolchain(listOf(it), findTool("ar") ?: "ar") }
        } else findTool("aarch64-linux-gnu-gcc")?.let { compiler ->
            LoaderToolchain(listOf(compiler), findTool("aarch64-linux-gnu-ar") ?: "ar")
        }
        else -> null
    }
}

val loaderSource = project.file("native/cef_loader.c")
val loaderHeader = project.file("src/nativeInterop/cinterop/cef_loader.h")

val buildLoaderTasks = cefArchives.keys.associateWith { platform ->
    val toolchain = nativeLoaderToolchain(platform)
    val loaderDir = layout.buildDirectory.dir("native/$platform").get().asFile
    val loaderLib = File(loaderDir, "libcef_loader.a")
    tasks.register("buildCefLoader${platform.replaceFirstChar { it.uppercase() }}") {
        group = "cef"
        description = "Builds the static libcef dynamic-loader shim for $platform."
        dependsOn(extractCefTasks.getValue(platform))
        onlyIf {
            if (toolchain == null) {
                logger.lifecycle("Skipping CEF loader build for $platform: no compatible C compiler/ar found")
            }
            toolchain != null
        }
        inputs.file(loaderSource)
        inputs.file(loaderHeader)
        outputs.file(loaderLib)
        doFirst {
            loaderDir.mkdirs()
            val objectFile = File(loaderDir, "cef_loader.o")
            val includeDist = cefDistDir(platform).absolutePath
            val includeShim = project.file("src/nativeInterop/cinterop").absolutePath
            val compile = toolchain!!.compiler + listOf(
                "-O2", "-fPIC", "-c",
                "-I$includeDist", "-I$includeShim",
                "-o", objectFile.absolutePath,
                loaderSource.absolutePath,
            )
            val compileProcess = ProcessBuilder(compile).inheritIO().start()
            check(compileProcess.waitFor() == 0) { "CEF loader compile failed for $platform" }
            val archive = ProcessBuilder(
                toolchain.archiver, "rcs", loaderLib.absolutePath, objectFile.absolutePath,
            ).inheritIO().start()
            check(archive.waitFor() == 0) { "CEF loader archive failed for $platform" }
        }
    }
}


fun findSevenZip(): String? {
    for (key in listOf("SEVEN_ZIP", "7Z")) {
        val value = System.getenv(key)?.takeIf { it.isNotBlank() } ?: continue
        val file = File(value)
        if (file.isFile && file.canExecute()) return file.absolutePath
    }
    findTool("7zz", "7zz.exe", "7z", "7z.exe", "7za", "7za.exe")?.let { return it }
    return listOf(
        "C:\\Program Files\\7-Zip\\7z.exe",
        "C:\\Program Files (x86)\\7-Zip\\7z.exe",
    ).firstOrNull { File(it).isFile }
}

fun copyAttributes(source: File, targetDir: File) {
    val process = ProcessBuilder("cp", "-a", source.absolutePath, targetDir.absolutePath).inheritIO().start()
    check(process.waitFor() == 0) { "Could not copy $source to $targetDir" }
}

fun findStripTool(platform: String): String? {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val candidates: List<String> = when (platform) {
        "linux64" -> buildList<String> {
            if (os.contains("linux") && (arch == "x86_64" || arch == "amd64")) add("strip")
            add("x86_64-linux-gnu-strip")
            add("x86_64-unknown-linux-gnu-strip")
        }
        "linuxarm64" -> buildList<String> {
            if (os.contains("linux") && (arch == "aarch64" || arch == "arm64")) add("strip")
            add("aarch64-linux-gnu-strip")
            add("aarch64-unknown-linux-gnu-strip")
        }
        else -> return null
    }
    return findTool(*candidates.toTypedArray())
}

val cefAttachmentDir = layout.buildDirectory.dir("cef-attachments").get().asFile
val cefStagingDir = layout.buildDirectory.dir("cef-staging").get().asFile

val packCefReleaseTasks = cefArchives.keys.associateWith { platform ->
    val distDir = cefDistDir(platform)
    val archiveFile = File(cefAttachmentDir, "${project.name}-${project.version}-$platform.7z")
    tasks.register("packCefRelease${platform.replaceFirstChar { it.uppercase() }}") {
        group = "publishing"
        description = "Packages the CEF $cefVersion release runtime for $platform into a maximum-level LZMA2 7z attachment."
        dependsOn(extractCefTasks.getValue(platform), buildHelperTasks.getValue(platform))
        stageCefResourcesTasks[platform]?.let { dependsOn(it) }
        inputs.files(project.fileTree(distDir) {
            include(
                "Release/**",
                "Resources/**",
                "cef_helper",
                "cef_helper.exe",
                "LICENSE.txt",
                "CREDITS.html",
            )
        })
        outputs.file(archiveFile)
        doLast {
            val releaseDir = File(distDir, "Release")
            check(releaseDir.isDirectory) { "CEF Release directory not found for $platform: ${releaseDir.absolutePath}" }
            val sevenZip = findSevenZip() ?: error(
                "7-Zip CLI not found (looked for 7zz, 7z, 7za and SEVEN_ZIP). " +
                    "Install 7-Zip or set SEVEN_ZIP to package CEF release attachments.",
            )
            val stripTool = if (platform.startsWith("linux")) findStripTool(platform) else null
            if (platform.startsWith("linux") && stripTool == null) {
                logger.warn(
                    "No ELF strip tool found for $platform; CEF 158 Linux libcef ships with ~1-2 GiB of " +
                        "debug symbols and the 7z attachment will be much larger than necessary",
                )
            }
            var packageDir = distDir
            var stagingDir: File? = null
            try {
                if (stripTool != null && platform.startsWith("linux")) {
                    // CEF 158's official Linux minimal archives ship unstripped libcef.so
                    // (1.49 GiB x64 / 2.54 GiB arm64, mostly DWARF .debug_* sections).
                    // Strip a staging copy so the published runtime stays ~100 MiB instead of ~300 MiB
                    // without modifying the extracted distribution used by the native tests.
                    val staging = File(cefStagingDir, platform)
                    if (staging.exists() && !staging.deleteRecursively()) {
                        error("Could not clean CEF staging directory: ${staging.absolutePath}")
                    }
                    check(staging.mkdirs() || staging.isDirectory) {
                        "Could not create CEF staging directory: ${staging.absolutePath}"
                    }
                    copyAttributes(releaseDir, staging)
                    val extras = listOf("LICENSE.txt", "CREDITS.html", "cef_helper")
                        .map { File(distDir, it) }
                        .filter { it.isFile }
                    if (extras.isNotEmpty()) {
                        val copyExtras = ProcessBuilder(
                            listOf("cp", "-a") + extras.map { it.absolutePath } + staging.absolutePath,
                        ).inheritIO().start()
                        check(copyExtras.waitFor() == 0) {
                            "Could not copy CEF metadata/helper into staging for $platform"
                        }
                    }
                    val strippedDir = File(staging, "Release")
                    for (name in listOf("libcef.so", "libvk_swiftshader.so")) {
                        val binary = File(strippedDir, name)
                        if (!binary.isFile) continue
                        val before = binary.length()
                        val strip = ProcessBuilder(
                            stripTool,
                            "--strip-debug",
                            "--strip-unneeded",
                            binary.absolutePath,
                        ).inheritIO().start()
                        check(strip.waitFor() == 0) {
                            "Failed to strip $name for $platform (exit=${strip.exitValue()})"
                        }
                        logger.lifecycle(
                            "Stripped $name for $platform: ${before / (1024 * 1024)} MiB -> " +
                                "${binary.length() / (1024 * 1024)} MiB",
                        )
                    }
                    stagingDir = staging
                    packageDir = staging
                }

                val items = buildList {
                    add("Release")
                    // Windows/Linux resources are staged into Release/ beside libcef;
                    // macOS resources live inside the framework bundle.
                    if (platform.startsWith("macos") && File(packageDir, "Resources").isDirectory) add("Resources")
                    for (name in listOf("LICENSE.txt", "CREDITS.html", "cef_helper", "cef_helper.exe")) {
                        if (File(packageDir, name).isFile) add(name)
                    }
                }
                cefAttachmentDir.mkdirs()
                if (archiveFile.exists() && !archiveFile.delete()) {
                    error("Could not replace existing CEF attachment: ${archiveFile.absolutePath}")
                }
                val command = listOf(
                    sevenZip,
                    "a",
                    "-t7z",
                    "-m0=lzma2",
                    "-mx=9",
                    "-mmt=on",
                    "-bd",
                    "-y",
                    archiveFile.absolutePath,
                ) + items
                logger.lifecycle("Packing CEF $platform release with 7z (LZMA2, -mx=9): ${archiveFile.absolutePath}")
                val process = ProcessBuilder(command).directory(packageDir).inheritIO().start()
                check(process.waitFor() == 0) {
                    "7-Zip failed to package CEF $platform release (exit=${process.exitValue()})"
                }
            } finally {
                stagingDir?.deleteRecursively()
            }
        }
    }
}

tasks.register("packCefReleases") {
    group = "publishing"
    description = "Packages all platform CEF $cefVersion releases as LZMA2 maximum-level 7z attachments."
    dependsOn(packCefReleaseTasks.values)
}

val hostCefPlatform = run {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    when {
        os.contains("mac") && (arch == "aarch64" || arch == "arm64") -> "macosarm64"
        os.contains("mac") -> "macosx64"
        os.contains("win") -> "windows64"
        arch == "aarch64" || arch == "arm64" -> "linuxarm64"
        else -> "linux64"
    }
}

tasks.register("prepareCefHost") {
    group = "cef"
    description = "Prepares CEF $cefVersion for the current host platform ($hostCefPlatform)."
    dependsOn(prepareCefTasks.getValue(hostCefPlatform))
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
            dependsOn(prepareCefTasks.getValue(hostCefPlatform))
            environment("CEF_DIST", cefDistDir(hostCefPlatform).absolutePath)
            // CefJvmSmoke is a main() smoke runner invoked by jvmCefSmoke, not a
            // JUnit test; Gradle 9 otherwise fails jvmTest for having no tests.
            failOnNoDiscoveredTests.set(false)
            testLogging {
                showStandardStreams = true
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }

    macosArm64()
    macosX64()
    linuxX64()
    linuxArm64()
    mingwX64()

    applyDefaultHierarchyTemplate()

    targets.withType<KotlinNativeTarget>().configureEach {
        val targetName = name
        val platform = cefPlatform(targetName)
        compilations.getByName("main") {
            cinterops.create("cef") {
                defFile(project.file("src/nativeInterop/cinterop/cef.def"))
                includeDirs(
                    project.file("src/nativeInterop/cinterop"),
                    cefDistDir(platform),
                )
                if (nativeLoaderToolchain(platform) != null) {
                    val loaderDir = layout.buildDirectory.dir("native/$platform").get().asFile
                    extraOpts("-libraryPath", loaderDir.absolutePath, "-staticLibrary", "libcef_loader.a")
                }
            }
        }
        tasks.matching { it.name == "cinteropCef${targetName.replaceFirstChar { it.uppercase() }}" }
            .configureEach {
                // The cinterop include dir is the whole distribution root, which
                // also contains the helper output. Depend on both producers so
                // Gradle's implicit-dependency validation stays clean.
                dependsOn(extractCefTasks.getValue(platform), buildHelperTasks.getValue(platform))
                stageCefResourcesTasks[platform]?.let { dependsOn(it) }
                if (nativeLoaderToolchain(platform) != null) {
                    dependsOn(buildLoaderTasks.getValue(platform))
                }
            }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.atomicfu)
            implementation(libs.kotlinx.coroutines.core)
        }
        jvmMain.dependencies {
            implementation(libs.jna)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmTest.dependencies {
            implementation(libs.junit.jupiter)
            runtimeOnly(libs.junit.platform.launcher)
        }
        val nativeTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
            }
        }
    }
}

// Native test binaries run on the host: make them depend on the host CEF
// distribution and receive its location through the environment.
val hostNativeTarget = when (hostCefPlatform) {
    "macosarm64" -> "macosArm64"
    "macosx64" -> "macosX64"
    "windows64" -> "mingwX64"
    "linuxarm64" -> "linuxArm64"
    else -> "linuxX64"
}
tasks.matching {
    it.name == "${hostNativeTarget}Test" ||
        it.name == "linkDebugTest${hostNativeTarget.replaceFirstChar { c -> c.uppercase() }}"
}.configureEach {
    dependsOn(prepareCefTasks.getValue(hostCefPlatform))
    val testTask = this
    when (testTask) {
        is org.gradle.api.tasks.testing.Test ->
            testTask.environment("CEF_DIST", cefDistDir(hostCefPlatform).absolutePath)
        is org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest ->
            testTask.environment("CEF_DIST", cefDistDir(hostCefPlatform).absolutePath)
    }
}

tasks.register<JavaExec>("jvmCefSmoke") {
    group = "verification"
    description = "Runs the JVM CEF off-screen rendering smoke check on the process main thread."
    dependsOn("jvmTestClasses", prepareCefTasks.getValue(hostCefPlatform))
    classpath = files(
        layout.buildDirectory.dir("classes/kotlin/jvm/test"),
        layout.buildDirectory.dir("classes/kotlin/jvm/main"),
    ) + configurations.getByName("jvmTestRuntimeClasspath")
    mainClass.set("cn.enaium.cef.CefJvmSmokeKt")
    workingDir = projectDir
    environment("CEF_DIST", cefDistDir(hostCefPlatform).absolutePath)
}

// Maven publication configured through the Vanniktech Maven Publish plugin.
mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("cn.enaium.cef", "cef-kmp", project.version.toString())
    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Empty(),
            sourcesJar = SourcesJar.Sources(),
        ),
    )
    pom {
        name.set("cef-kmp")
        description.set("Kotlin Multiplatform bindings for Chromium Embedded Framework (CEF)")
    }
}

// Attach each platform's CEF runtime release .7z archive to the root KMP publication.
extensions.configure<PublishingExtension> {
    publications.withType<MavenPublication>().configureEach {
        if (name == "kotlinMultiplatform") {
            for ((platform, packTask) in packCefReleaseTasks) {
                val archive = File(cefAttachmentDir, "${project.name}-${project.version}-$platform.7z")
                artifact(archive) {
                    classifier = platform
                    extension = "7z"
                    builtBy(packTask)
                }
            }
        }
    }
}
