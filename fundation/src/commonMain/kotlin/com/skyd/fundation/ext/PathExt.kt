package com.skyd.fundation.ext

import co.touchlab.kermit.Logger
import kotlinx.io.IOException
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.FileNotFoundException
import kotlinx.io.files.FileSystem
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

expect val Path.lastModifiedTime: Long?

private val iosDataContainer = Regex(
    "^/.*/Containers/Data/Application/[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}/"
)

// The container UUID can change when an installed app is updated.
fun iosContainerRelativePath(path: String): String? =
    iosDataContainer.find(path)?.let { path.substring(it.range.last + 1) }

val Path.isDirectory: Boolean
    get() = SystemFileSystem.metadataOrNull(this)?.isDirectory == true

val Path.isFile: Boolean
    get() = SystemFileSystem.metadataOrNull(this)?.isRegularFile == true

val Path.nameWithoutExtension: String
    get() = name.substringBeforeLast(".")

val Path.extension: String
    get() = name.substringAfterLast('.', "")

val Path.size: Long
    get() = SystemFileSystem.metadataOrNull(this)?.size ?: 0L

fun Path.list(): Collection<Path> = SystemFileSystem.list(this)

fun Path.exists(): Boolean = SystemFileSystem.exists(this)

fun Path.createDirectories(mustCreate: Boolean = false): Boolean = runCatching {
    SystemFileSystem.createDirectories(this, mustCreate)
}.onFailure { Logger.e(it.message.orEmpty()) }.getOrNull() != null

fun Path.atomicMove(destination: Path): Boolean = runCatching {
    SystemFileSystem.atomicMove(this, destination)
}.onFailure { Logger.e(it.message.orEmpty()) }.getOrNull() != null

fun Path.rename(name: String): Boolean = runCatching {
    SystemFileSystem.atomicMove(this, parent?.let { Path(it, name) } ?: Path(name))
}.onFailure { Logger.e(it.message.orEmpty()) }.getOrNull() != null

fun Path.source(): Source = SystemFileSystem.source(this).buffered()

fun Path.sink(append: Boolean = false): Sink = SystemFileSystem.sink(this, append).buffered()

fun Path.deleteRecursively(mustExist: Boolean = true) = runCatching {
    SystemFileSystem.deleteRecursively(this, mustExist)
}.onFailure { Logger.e(it.message.orEmpty()) }.getOrNull()

fun FileSystem.deleteRecursively(path: Path, mustExist: Boolean = true): Long {
    if (mustExist && !path.exists()) throw FileNotFoundException("File does not exist: $path")

    var size = 0L

    val queue = ArrayDeque<Path>()
    queue.add(path)

    while (queue.isNotEmpty()) {
        val currentPath = queue.first()
        val metadata = metadataOrNull(currentPath)
            ?: throw IOException("Can not get the metadata")
        when {
            metadata.isRegularFile -> {
                delete(currentPath)
                size += metadata.size
                queue.removeFirst()
            }

            metadata.isDirectory -> {
                val list = list(currentPath)
                if (list.isEmpty()) {
                    delete(currentPath)
                    queue.removeFirst()
                } else queue.addAll(0, list)
            }

            else -> throw IOException("Path is neither a file nor a directory: $path")
        }
    }
    return size
}

fun Path.walk(
    option: PathWalkOption = PathWalkOption.Default,
    onEnter: (Path) -> Boolean = { true },
): Sequence<Path> = SystemFileSystem.walk(this, option, onEnter)

fun FileSystem.walk(
    path: Path,
    option: PathWalkOption = PathWalkOption.Default,
    onEnter: (Path) -> Boolean = { true },
): Sequence<Path> =
    sequence {
        if (!path.exists()) return@sequence
        val queue = ArrayDeque<Path>()
        queue.add(path)

        if (option.breadthFirst) {
            while (queue.isNotEmpty()) {
                val currentPath = queue.removeFirst()
                val metadata = metadataOrNull(currentPath)
                    ?: throw IOException("Can not get the metadata")
                when {
                    metadata.isRegularFile -> yield(currentPath)
                    metadata.isDirectory -> {
                        if (onEnter(currentPath)) {
                            queue.addAll(list(currentPath))
                        }
                        yield(currentPath)
                    }

                    else -> throw IOException("Path is neither a file nor a directory: $path")
                }
            }
        } else {
            while (queue.isNotEmpty()) {
                val currentPath = queue.removeFirst()
                val metadata = metadataOrNull(currentPath)
                    ?: throw IOException("Can not get the metadata")
                when {
                    metadata.isRegularFile -> yield(currentPath)
                    metadata.isDirectory -> {
                        if (onEnter(currentPath)) {
                            queue.addAll(0, list(currentPath))
                        }
                        yield(currentPath)
                    }

                    else -> throw IOException("Path is neither a file nor a directory: $path")
                }
            }
        }
    }

class PathWalkOption internal constructor(val breadthFirst: Boolean) {
    companion object {
        val Default = PathWalkOption(false)
        val BreadthFirst = PathWalkOption(true)
    }
}
