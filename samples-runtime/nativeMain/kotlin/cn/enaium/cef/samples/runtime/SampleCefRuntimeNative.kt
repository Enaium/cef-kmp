@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package cn.enaium.cef.samples.runtime

import cn.enaium.cef.CefRuntime
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import kotlin.native.OsFamily
import kotlin.native.Platform
import platform.posix.F_OK
import platform.posix.X_OK
import platform.posix.access
import platform.posix.closedir
import platform.posix.getcwd
import platform.posix.getenv
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.remove
import platform.posix.system

private val nativeIsWindows: Boolean = Platform.osFamily == OsFamily.WINDOWS

actual fun sampleCefPlatform(): String {
    val arch = Platform.cpuArchitecture.name.lowercase()
    return when (Platform.osFamily) {
        OsFamily.MACOSX -> if (arch == "arm64" || arch == "aarch64") "macosarm64" else "macosx64"
        OsFamily.WINDOWS -> "windows64"
        else -> if (arch == "arm64" || arch == "aarch64") "linuxarm64" else "linux64"
    }
}

actual fun sampleEnsureCefRuntime(): String {
    if (CefRuntime.isLoaded) {
        return CefRuntime.loadedDistDir ?: error("CEF is loaded but its distribution directory is unknown")
    }

    val platform = sampleCefPlatform()
    val explicit = getenv("CEF_DIST")?.toKString()?.takeIf { it.isNotBlank() }
    if (explicit != null) {
        val dir = normalizePath(explicit)
        check(isUsableSource(dir, platform)) {
            "CEF_DIST points to '$dir', which is not a valid CEF distribution " +
                "(expected Release library, cef_helper and resources)"
        }
        println("[cef-sample] using CEF distribution from override: $dir")
        CefRuntime.load(dir)
        return dir
    }

    val version = sampleCefRuntimeVersion()
    val destination = runtimeDir(platform, version)
    if (isReadyRuntime(destination, platform)) {
        println("[cef-sample] using placed CEF runtime: $destination")
        CefRuntime.load(destination)
        return destination
    }

    val cwd = normalizePath(currentWorkingDirectory())
    val source = findSourceDist(cwd, platform)
    if (source != null) {
        println("[cef-sample] placing CEF runtime ($platform $version): $source -> $destination")
        deployDist(source, destination, platform)
    } else {
        val archive = findCefArchive(cwd, platform) ?: error(
            "CEF runtime not found. Searched for a CEF distribution or a cef-kmp-*-$platform.7z " +
                "archive from $cwd upwards. Run :cef-kmp:prepareCefHost, set CEF_DIST, " +
                "or place the Maven CEF .7z attachment nearby.",
        )
        println("[cef-sample] extracting CEF runtime ($platform $version): $archive -> $destination")
        extractArchive(archive, destination, platform)
    }

    check(isReadyRuntime(destination, platform)) {
        "CEF runtime placement failed: $destination is missing Release/cef_helper/resources after deployment"
    }
    println("[cef-sample] CEF runtime ready: $destination")
    CefRuntime.load(destination)
    return destination
}

actual fun sampleEnsureParentDirectory(path: String) {
    val parent = parentPath(normalizePath(path))
    if (parent != null) makeDirs(parent)
}

private fun normalizePath(path: String): String =
    if (nativeIsWindows) path.replace('/', '\\') else path

private fun joinPath(base: String, child: String): String {
    val b = base.replace('\\', '/').trimEnd('/')
    val c = child.replace('\\', '/').trimStart('/')
    return normalizePath(if (b.isEmpty()) c else "$b/$c")
}

private fun parentPath(path: String): String? {
    val normalized = path.trimEnd('/', '\\')
    val index = maxOf(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'))
    if (index < 0) return null
    if (index == 0) return "/"
    if (nativeIsWindows && index == 2 && normalized[1] == ':') return normalized.substring(0, 3)
    return normalized.substring(0, index)
}

private fun currentWorkingDirectory(): String = memScoped {
    val buffer = allocArray<ByteVar>(4096)
    val result = getcwd(buffer, 4096.convert())
    check(result != null) { "getcwd failed" }
    buffer.toKString()
}

private fun runtimeDir(platform: String, version: String): String {
    val override = getenv("CEF_SAMPLE_RUNTIME_DIR")?.toKString()?.takeIf { it.isNotBlank() }
    if (override != null) return normalizePath(override)
    return joinPath(currentWorkingDirectory(), "build/cef-runtime/$platform-$version")
}

private fun fileExists(path: String): Boolean =
    access(normalizePath(path), F_OK) == 0

private fun isDirectory(path: String): Boolean {
    val dir = opendir(normalizePath(path)) ?: return false
    closedir(dir)
    return true
}

private fun isFile(path: String): Boolean = fileExists(path) && !isDirectory(path)

private fun listEntryNames(path: String): List<String> {
    val dir = opendir(normalizePath(path)) ?: return emptyList()
    val names = mutableListOf<String>()
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name != "." && name != "..") names += name
        }
    } finally {
        closedir(dir)
    }
    return names
}

private fun shellQuote(value: String): String =
    if (nativeIsWindows) {
        "\"" + value.replace("\"", "\\\"") + "\""
    } else {
        "'" + value.replace("'", "'\\''") + "'"
    }

private fun runCommand(command: String): Int = system(command)

private fun checkCommand(command: String) {
    val code = runCommand(command)
    check(code == 0) { "Command failed (exit=$code): $command" }
}

private fun robocopyCommand(source: String, target: String): String =
    "robocopy ${shellQuote(normalizePath(source))} ${shellQuote(normalizePath(target))} " +
        "/E /COPY:DAT /DCOPY:DAT /NFL /NDL /NJH /NJS /NP"

private fun makeDirs(path: String) {
    if (isDirectory(path)) return
    if (nativeIsWindows) {
        val code = runCommand("mkdir ${shellQuote(normalizePath(path))}")
        check(isDirectory(path)) { "Could not create directory $path (exit=$code)" }
    } else {
        checkCommand("mkdir -p ${shellQuote(path)}")
        check(isDirectory(path)) { "Could not create directory $path" }
    }
}

private fun removeTree(path: String) {
    if (!fileExists(path)) return
    if (isDirectory(path)) {
        if (nativeIsWindows) {
            val code = runCommand("rmdir /s /q ${shellQuote(normalizePath(path))}")
            check(!fileExists(path)) { "Could not remove directory $path (exit=$code)" }
        } else {
            checkCommand("rm -rf ${shellQuote(path)}")
        }
    } else {
        remove(normalizePath(path))
    }
}

private fun copyTree(source: String, target: String) {
    makeDirs(target)
    if (nativeIsWindows) {
        val code = runCommand(robocopyCommand(source, target))
        check(code in 0..7) { "robocopy failed (exit=$code): $source -> $target" }
    } else {
        checkCommand("cp -a ${shellQuote(source)}/. ${shellQuote(target)}/")
    }
}

private fun copyFile(source: String, target: String) {
    val targetParent = parentPath(target)
    if (targetParent != null) makeDirs(targetParent)
    if (nativeIsWindows) {
        checkCommand("copy /Y ${shellQuote(normalizePath(source))} ${shellQuote(normalizePath(target))} >nul")
    } else {
        checkCommand("cp -a ${shellQuote(source)} ${shellQuote(target)}")
    }
}

private fun movePath(source: String, target: String) {
    if (nativeIsWindows) {
        checkCommand("move ${shellQuote(normalizePath(source))} ${shellQuote(normalizePath(target))} >nul")
    } else {
        checkCommand("mv ${shellQuote(source)} ${shellQuote(target)}")
    }
}

private fun releaseDir(root: String): String {
    val release = joinPath(root, "Release")
    return if (isDirectory(release)) release else root
}

private fun libraryFile(root: String, platform: String): String {
    val release = releaseDir(root)
    return when {
        platform.startsWith("macos") ->
            joinPath(release, "Chromium Embedded Framework.framework/Chromium Embedded Framework")
        platform == "windows64" -> joinPath(release, "libcef.dll")
        else -> joinPath(release, "libcef.so")
    }
}

private fun helperFile(root: String, platform: String): String =
    joinPath(root, if (platform == "windows64") "cef_helper.exe" else "cef_helper")

private fun isMacPlatform(platform: String): Boolean = platform.startsWith("macos")

private fun hasStagedResources(root: String, platform: String): Boolean {
    val release = releaseDir(root)
    return if (isMacPlatform(platform)) {
        isFile(joinPath(release, "Chromium Embedded Framework.framework/Resources/icudtl.dat"))
    } else {
        isFile(joinPath(release, "icudtl.dat")) &&
            isFile(joinPath(release, "resources.pak")) &&
            isDirectory(joinPath(release, "locales"))
    }
}

private fun isUsableSource(root: String, platform: String): Boolean =
    isDirectory(root) &&
        isFile(libraryFile(root, platform)) &&
        isFile(helperFile(root, platform)) &&
        (hasStagedResources(root, platform) || isDirectory(joinPath(root, "Resources")))

private fun isReadyRuntime(root: String, platform: String): Boolean =
    isDirectory(root) &&
        isFile(libraryFile(root, platform)) &&
        isFile(helperFile(root, platform)) &&
        hasStagedResources(root, platform)

private fun findSourceDist(cwd: String, platform: String): String? {
    val relativeCandidates = listOf(
        "cef-kmp/build/cef/$platform/dist",
        "cef/$platform/dist",
        "cef/$platform",
        "cef",
        "dist/$platform",
    )
    var current: String? = cwd
    while (current != null) {
        if (isUsableSource(current, platform)) return current
        for (relative in relativeCandidates) {
            val candidate = joinPath(current, relative)
            if (isUsableSource(candidate, platform)) return candidate
        }
        current = parentPath(current)
    }
    return null
}

private fun findCefArchive(cwd: String, platform: String): String? {
    var current: String? = cwd
    while (current != null) {
        val dirs = listOf(
            current,
            joinPath(current, "cef-kmp/build/cef-attachments"),
            joinPath(current, "cef-attachments"),
            joinPath(current, "cef"),
        )
        for (dir in dirs) {
            if (!isDirectory(dir)) continue
            val match = listEntryNames(dir)
                .filter { it.startsWith("cef-kmp-") && it.endsWith("-$platform.7z") }
                .sorted()
                .firstOrNull()
            if (match != null) return joinPath(dir, match)
        }
        current = parentPath(current)
    }
    return null
}

private fun deployDist(source: String, destination: String, platform: String) {
    val parent = parentPath(destination) ?: error("No parent directory for $destination")
    makeDirs(parent)
    val temp = "$destination.tmp"
    removeTree(temp)
    makeDirs(temp)
    try {
        val targetRelease = joinPath(temp, "Release")
        makeDirs(targetRelease)
        copyTree(releaseDir(source), targetRelease)
        copyFile(helperFile(source, platform), helperFile(temp, platform))
        if (!isMacPlatform(platform) && !isFile(joinPath(targetRelease, "icudtl.dat"))) {
            val rawResources = joinPath(source, "Resources")
            if (isDirectory(rawResources)) copyTree(rawResources, targetRelease)
        }
        if (isMacPlatform(platform) && isDirectory(joinPath(source, "Resources"))) {
            copyTree(joinPath(source, "Resources"), joinPath(temp, "Resources"))
        }
        for (name in listOf("LICENSE.txt", "CREDITS.html")) {
            val file = joinPath(source, name)
            if (isFile(file)) copyFile(file, joinPath(temp, name))
        }
        if (!platform.startsWith("windows")) {
            runCommand("chmod +x ${shellQuote(helperFile(temp, platform))}")
        }
        removeTree(destination)
        movePath(temp, destination)
    } catch (error: Throwable) {
        removeTree(temp)
        throw error
    }
}

private fun extractArchive(archive: String, destination: String, platform: String) {
    val sevenZip = findSevenZip() ?: error(
        "7-Zip CLI not found (looked for 7zz/7z/7za and SEVEN_ZIP). " +
            "Install 7-Zip, set SEVEN_ZIP, or set CEF_DIST to a CEF distribution directory.",
    )
    val parent = parentPath(destination) ?: error("No parent directory for $destination")
    makeDirs(parent)
    val temp = "$destination.tmp"
    removeTree(temp)
    makeDirs(temp)
    try {
        val command = "${shellQuote(sevenZip)} x -y -bb0 -o${shellQuote(temp)} ${shellQuote(archive)}"
        val code = runCommand(command)
        check(code == 0) { "7-Zip failed to extract $archive (exit=$code)" }
        if (!isMacPlatform(platform) && !isFile(joinPath(temp, "Release/icudtl.dat"))) {
            val rawResources = joinPath(temp, "Resources")
            if (isDirectory(rawResources)) copyTree(rawResources, joinPath(temp, "Release"))
        }
        removeTree(destination)
        movePath(temp, destination)
    } catch (error: Throwable) {
        removeTree(temp)
        throw error
    }
}

private fun findSevenZip(): String? {
    for (key in listOf("SEVEN_ZIP", "7Z")) {
        val value = getenv(key)?.toKString()?.takeIf { it.isNotBlank() } ?: continue
        if (isFile(value)) return normalizePath(value)
    }
    val names = if (nativeIsWindows) {
        listOf("7z.exe", "7zz.exe", "7za.exe")
    } else {
        listOf("7zz", "7z", "7za")
    }
    val pathSeparator = if (nativeIsWindows) ';' else ':'
    for (dir in getenv("PATH")?.toKString().orEmpty().split(pathSeparator)) {
        if (dir.isBlank()) continue
        for (name in names) {
            val candidate = joinPath(dir, name)
            if (isFile(candidate) && (nativeIsWindows || access(candidate, X_OK) == 0)) return candidate
        }
    }
    if (nativeIsWindows) {
        for (path in listOf(
            "C:/Program Files/7-Zip/7z.exe",
            "C:/Program Files (x86)/7-Zip/7z.exe",
        )) {
            if (isFile(path)) return normalizePath(path)
        }
    }
    return null
}
