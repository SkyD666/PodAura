package com.skyd.podaura.buildlogic

import org.gradle.api.Project
import org.gradle.nativeplatform.platform.internal.Architectures
import org.gradle.nativeplatform.platform.internal.DefaultNativePlatform

enum class DesktopTargetOs {
    MacOs,
    Windows,
    Linux,
    Other,
}

enum class DesktopTargetArch {
    Arm64,
    X64,
    Other,
}

data class DesktopTarget(
    val os: DesktopTargetOs,
    val arch: DesktopTargetArch,
) {
    val isMacOs: Boolean get() = os == DesktopTargetOs.MacOs
    val isWindows: Boolean get() = os == DesktopTargetOs.Windows
    val isLinux: Boolean get() = os == DesktopTargetOs.Linux
    val isArm64: Boolean get() = arch == DesktopTargetArch.Arm64
    val isX64: Boolean get() = arch == DesktopTargetArch.X64
}

/**
 * Resolves the target OS and architecture for JVM desktop packaging.
 *
 * Defaults to the host OS and the JVM architecture running Gradle (not physical CPU under Rosetta)
 * unless overridden via `-Ppodaura.desktopTargetOs=...` and/or `-Ppodaura.desktopTargetArch=...`
 * for cross-platform packaging.
 */
fun resolveDesktopTarget(project: Project): DesktopTarget {
    val osOverride = project.providers.gradleProperty("podaura.desktopTargetOs").orNull
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.isNotEmpty() }
    val archOverride = project.providers.gradleProperty("podaura.desktopTargetArch").orNull
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.isNotEmpty() }

    val os = when (osOverride) {
        null -> {
            val currentOs = DefaultNativePlatform.getCurrentOperatingSystem()
            when {
                currentOs.isMacOsX -> DesktopTargetOs.MacOs
                currentOs.isWindows -> DesktopTargetOs.Windows
                currentOs.isLinux -> DesktopTargetOs.Linux
                else -> DesktopTargetOs.Other
            }
        }

        "macos", "mac", "osx", "darwin" -> DesktopTargetOs.MacOs
        "windows", "win" -> DesktopTargetOs.Windows
        "linux" -> DesktopTargetOs.Linux
        else -> error("Unsupported podaura.desktopTargetOs: $osOverride")
    }

    val arch = when (archOverride) {
        null -> {
            val currentArch = Architectures.forInput(System.getProperty("os.arch"))
            when {
                currentArch.isArm64 -> DesktopTargetArch.Arm64
                currentArch.isAmd64 -> DesktopTargetArch.X64
                else -> DesktopTargetArch.Other
            }
        }

        "arm64", "aarch64" -> DesktopTargetArch.Arm64
        "x64", "x86_64", "amd64" -> DesktopTargetArch.X64
        else -> error("Unsupported podaura.desktopTargetArch: $archOverride")
    }

    return DesktopTarget(os = os, arch = arch)
}
