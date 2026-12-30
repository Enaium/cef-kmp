package cn.enaium.cef.samples.runtime

import cn.enaium.cef.CefRuntime
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

actual fun sampleCefPlatform(): String {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    return when {
        os.contains("mac") && (arch == "aarch64" || arch == "arm64") -> "macosarm64"
        os.contains("mac") -> "macosx64"
        os.contains("win") -> "windows64"
        arch == "aarch64" || arch == "arm64" -> "linuxarm64"
        else -> "linux64"
    }
}

actual fun sampleEnsureCefRuntime(): String {
    if (CefRuntime.isLoaded) {
        return CefRuntime.loadedDistDir ?: error("CEF is loaded but its distribution directory is unknown")
    }

    val platform = sampleCefPlatform()
    val explicit = System.getProperty("cef.dist.dir")?.takeIf { it.isNotBlank() }
        ?: System.getenv("CEF_DIST")?.takeIf { it.isNotBlank() }
    if (explicit != null) {
        val dir = File(explicit).absoluteFile
        check(isUsableSource(dir, platform)) {
            "CEF_DIST/cef.dist.dir points to '${dir.path}', which is not a valid CEF distribution " +
                "(expected Release library, cef_helper and resources)"
        }
        println("[cef-sample] using CEF distribution from override: ${dir.path}")
        CefRuntime.load(dir.path)
        return dir.path
    }

    val version = sampleCefRuntimeVersion()
    val destination = runtimeDir(platform, version)
    if (isReadyRuntime(destination, platform)) {
        println("[cef-sample] using placed CEF runtime: ${destination.path}")
        CefRuntime.load(destination.path)
        return destination.path
    }

    val cwd = File(System.getProperty("user.dir") ?: ".").absoluteFile
    val source = findSourceDist(cwd, platform)
    if (source != null) {
        println("[cef-sample] placing CEF runtime ($platform $version): ${source.path} -> ${destination.path}")
        deployDist(source, destination, platform)
    } else {
        val archive = findCefArchive(cwd, platform) ?: error(
            "CEF runtime not found. Searched for a CEF distribution or a cef-kmp-*-$platform.7z " +
                "archive from ${cwd.path} upwards. Run :cef-kmp:prepareCefHost, set CEF_DIST, " +
                "or place the Maven CEF .7z attachment nearby.",
        )
        println("[cef-sample] extracting CEF runtime ($platform $version): ${archive.path} -> ${destination.path}")
        extractArchive(archive, destination, platform)
    }

    check(isReadyRuntime(destination, platform)) {
        "CEF runtime placement failed: ${destination.path} is missing Release/cef_helper/resources after deployment"
    }
    println("[cef-sample] CEF runtime ready: ${destination.path}")
    CefRuntime.load(destination.path)
    return destination.path
}

actual fun sampleEnsureParentDirectory(path: String) {
    File(path).absoluteFile.parentFile?.mkdirs()
}

private fun runtimeDir(platform: String, version: String): File {
    val override = System.getProperty("cef.sample.runtime.dir")?.takeIf { it.isNotBlank() }
        ?: System.getenv("CEF_SAMPLE_RUNTIME_DIR")?.takeIf { it.isNotBlank() }
    if (override != null) return File(override).absoluteFile
    val cwd = File(System.getProperty("user.dir") ?: ".").absoluteFile
    return File(cwd, "build/cef-runtime/$platform-$version")
}

private fun ancestors(start: File): Sequence<File> =
    generateSequence(start.absoluteFile) { current ->
        current.parentFile?.takeIf { it != current }
    }

private fun releaseDir(root: File): File {
    val release = File(root, "Release")
    return if (release.isDirectory) release else root
}

private fun libraryFile(root: File, platform: String): File {
    val release = releaseDir(root)
    return when {
        platform.startsWith("macos") ->
            File(release, "Chromium Embedded Framework.framework/Chromium Embedded Framework")
        platform == "windows64" -> File(release, "libcef.dll")
        else -> File(release, "libcef.so")
    }
}

private fun helperFile(root: File, platform: String): File =
    File(root, if (platform == "windows64") "cef_helper.exe" else "cef_helper")

private fun hasStagedResources(root: File, platform: String): Boolean {
    val release = releaseDir(root)
    return if (platform.startsWith("macos")) {
        File(release, "Chromium Embedded Framework.framework/Resources/icudtl.dat").isFile
    } else {
        File(release, "icudtl.dat").isFile &&
            File(release, "resources.pak").isFile &&
            File(release, "locales").isDirectory
    }
}

private fun isUsableSource(root: File, platform: String): Boolean =
    root.isDirectory &&
        libraryFile(root, platform).isFile &&
        helperFile(root, platform).isFile &&
        (hasStagedResources(root, platform) || File(root, "Resources").isDirectory)

private fun isReadyRuntime(root: File, platform: String): Boolean =
    root.isDirectory &&
        libraryFile(root, platform).isFile &&
        helperFile(root, platform).isFile &&
        hasStagedResources(root, platform)

private fun findSourceDist(cwd: File, platform: String): File? {
    val relativeCandidates = listOf(
        "cef-kmp/build/cef/$platform/dist",
        "cef/$platform/dist",
        "cef/$platform",
        "cef",
        "dist/$platform",
    )
    for (root in ancestors(cwd)) {
        if (isUsableSource(root, platform)) return root
        for (relative in relativeCandidates) {
            val candidate = File(root, relative)
            if (isUsableSource(candidate, platform)) return candidate
        }
    }
    return null
}

private fun findCefArchive(cwd: File, platform: String): File? {
    for (root in ancestors(cwd)) {
        val dirs = listOf(
            root,
            File(root, "cef-kmp/build/cef-attachments"),
            File(root, "cef-attachments"),
            File(root, "cef"),
        )
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val match = dir.listFiles()?.filter {
                it.isFile && it.name.startsWith("cef-kmp-") && it.name.endsWith("-$platform.7z")
            }?.sortedBy { it.name }?.firstOrNull()
            if (match != null) return match
        }
    }
    return null
}

private fun deployDist(source: File, destination: File, platform: String) {
    val parent = destination.parentFile ?: error("No parent directory for ${destination.path}")
    parent.mkdirs()
    val temp = File(parent, ".${destination.name}.tmp-${ProcessHandle.current().pid()}")
    temp.deleteRecursively()
    check(temp.mkdirs()) { "Could not create temporary directory ${temp.path}" }
    try {
        val targetRelease = File(temp, "Release").apply { mkdirs() }
        copyTree(releaseDir(source), targetRelease)
        Files.copy(
            helperFile(source, platform).toPath(),
            helperFile(temp, platform).toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.COPY_ATTRIBUTES,
        )
        if (!platform.startsWith("macos") && !File(targetRelease, "icudtl.dat").isFile) {
            val rawResources = File(source, "Resources")
            if (rawResources.isDirectory) copyTree(rawResources, targetRelease)
        }
        if (platform.startsWith("macos") && File(source, "Resources").isDirectory) {
            copyTree(File(source, "Resources"), File(temp, "Resources"))
        }
        for (name in listOf("LICENSE.txt", "CREDITS.html")) {
            val file = File(source, name)
            if (file.isFile) {
                Files.copy(
                    file.toPath(),
                    File(temp, name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES,
                )
            }
        }
        if (platform != "windows64") helperFile(temp, platform).setExecutable(true, false)
        destination.deleteRecursively()
        check(temp.renameTo(destination)) { "Could not move ${temp.path} to ${destination.path}" }
    } catch (error: Throwable) {
        temp.deleteRecursively()
        throw error
    }
}

private fun extractArchive(archive: File, destination: File, platform: String) {
    val sevenZip = findSevenZip() ?: error(
        "7-Zip CLI not found (looked for 7zz/7z/7za and SEVEN_ZIP). " +
            "Install 7-Zip, set SEVEN_ZIP, or set CEF_DIST to a CEF distribution directory.",
    )
    val parent = destination.parentFile ?: error("No parent directory for ${destination.path}")
    parent.mkdirs()
    val temp = File(parent, ".${destination.name}.tmp-${ProcessHandle.current().pid()}")
    temp.deleteRecursively()
    check(temp.mkdirs()) { "Could not create temporary directory ${temp.path}" }
    try {
        val process = ProcessBuilder(
            sevenZip,
            "x",
            "-y",
            "-bb0",
            "-o${temp.absolutePath}",
            archive.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        check(process.waitFor() == 0) {
            "7-Zip failed to extract ${archive.path} (exit=${process.exitValue()}): ${output.take(400)}"
        }
        if (!platform.startsWith("macos") && !File(temp, "Release/icudtl.dat").isFile) {
            val rawResources = File(temp, "Resources")
            if (rawResources.isDirectory) copyTree(rawResources, File(temp, "Release"))
        }
        destination.deleteRecursively()
        check(temp.renameTo(destination)) { "Could not move ${temp.path} to ${destination.path}" }
    } catch (error: Throwable) {
        temp.deleteRecursively()
        throw error
    }
}

private fun findSevenZip(): String? {
    for (key in listOf("SEVEN_ZIP", "7Z")) {
        val value = System.getenv(key)?.takeIf { it.isNotBlank() } ?: continue
        val file = File(value)
        if (file.isFile) return file.absolutePath
    }
    val windows = System.getProperty("os.name").lowercase().contains("win")
    val names = if (windows) listOf("7zz.exe", "7z.exe", "7za.exe") else listOf("7zz", "7z", "7za")
    val pathDirs = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
    for (dir in pathDirs) {
        for (name in names) {
            val file = File(dir, name)
            if (file.isFile) return file.absolutePath
        }
    }
    if (windows) {
        for (path in listOf(
            "C:\\Program Files\\7-Zip\\7z.exe",
            "C:\\Program Files (x86)\\7-Zip\\7z.exe",
        )) {
            val file = File(path)
            if (file.isFile) return file.absolutePath
        }
    }
    return null
}

private fun copyTree(source: File, target: File) {
    val sourcePath = source.toPath()
    val targetPath = target.toPath()
    Files.walkFileTree(sourcePath, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.createDirectories(targetPath.resolve(sourcePath.relativize(dir)))
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val dest = targetPath.resolve(sourcePath.relativize(file))
            dest.parent?.let { Files.createDirectories(it) }
            if (Files.isSymbolicLink(file)) {
                Files.deleteIfExists(dest)
                Files.createSymbolicLink(dest, Files.readSymbolicLink(file))
            } else {
                Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            }
            return FileVisitResult.CONTINUE
        }
    })
}
