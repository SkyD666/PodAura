import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.KonanTarget

val sourceDirectory = layout.projectDirectory.dir("src/macosMain/objc")
val outputDirectory = layout.buildDirectory.dir("generated/desktopSync").get().asFile
val objectFile = outputDirectory.resolve("PodAuraBackground.o")
val library = outputDirectory.resolve("libPodAuraBackground.a")

val compileMacosBackgroundSync = tasks.register<Exec>("compileMacosBackgroundSync") {
    group = "build"
    description = "Compiles the Objective-C background sync bridge for macOS ARM64."
    inputs.dir(sourceDirectory)
    outputs.file(objectFile)
    commandLine(
        "xcrun", "clang", "-arch", "arm64", "-fobjc-arc", "-fblocks",
        "-mmacosx-version-min=12.0", "-c", sourceDirectory.file("PodAuraBackground.m").asFile,
        "-o", objectFile,
    )
}

val archiveMacosBackgroundSync = tasks.register<Exec>("archiveMacosBackgroundSync") {
    group = "build"
    description = "Packages the macOS background sync bridge into a static library for Kotlin/Native."
    dependsOn(compileMacosBackgroundSync)
    inputs.file(objectFile)
    outputs.file(library)
    commandLine("xcrun", "ar", "rcs", library, objectFile)
}

extensions.configure<KotlinMultiplatformExtension> {
    targets.withType<KotlinNativeTarget>().configureEach {
        if (konanTarget != KonanTarget.MACOS_ARM64) return@configureEach
        val interop = compilations.getByName("main").cinterops.create("desktopSync") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/desktopSync.def"))
            includeDirs(sourceDirectory.asFile)
            extraOpts("-libraryPath", outputDirectory.absolutePath)
        }
        tasks.named(interop.interopProcessingTaskName).configure {
            dependsOn(archiveMacosBackgroundSync)
            inputs.file(library)
        }
    }
}
