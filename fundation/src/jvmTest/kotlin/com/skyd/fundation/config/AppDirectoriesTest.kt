package com.skyd.fundation.config

import com.skyd.fundation.BuildKonfig
import java.io.File
import java.net.URLClassLoader
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppDirectoriesTest {
    @Test
    fun linuxPathsHonorXdgOverridesAndIsolateBuildOwnedStorage() {
        val home = createTempDirectory("podaura xdg home").toFile()
        try {
            val data = File(home, "custom data").path
            val cache = File(home, "custom cache").path
            val releaseResources = File(home, "release resources")
            File(releaseResources, "META-INF/podaura-release").apply {
                parentFile.mkdirs()
                createNewFile()
            }
            val cases = listOf(null to null, "" to "", "relative" to "~/cache", data to cache, data to null)
            for ((dataHome, cacheHome) in cases) {
                val expectedData = File(if (dataHome == data) data else File(home, ".local/share").path, BuildKonfig.packageName)
                val expectedCache = File(if (cacheHome == cache) cache else File(home, ".cache").path, BuildKonfig.packageName)
                for (resources in listOf(null, releaseResources)) {
                    val suffix = if (resources == null) "-debug" else ""
                    assertEquals(
                        expected = listOf(
                            expectedData.path, expectedCache.path,
                            File(expectedData, "Database$suffix").path,
                            File(expectedData, "DataStore$suffix").path,
                            File(expectedData, "Video$suffix").path,
                            File(expectedData, "Pictures/FeedIcon$suffix").path,
                            "mediaLibLocation$suffix", "mediaLibLocationBookmark$suffix",
                        ),
                        actual = probe(home = home, dataHome = dataHome, cacheHome = cacheHome, resources = resources),
                    )
                }
            }
        } finally {
            home.deleteRecursively()
        }
    }

    private fun probe(home: File, dataHome: String?, cacheHome: String?, resources: File?): List<String> {
        val classpath = generateSequence(javaClass.classLoader) { it.parent }
            .filterIsInstance<URLClassLoader>().flatMap { it.urLs.asSequence() }
            .map { File(it.toURI()).path }
            .plus(System.getProperty("java.class.path").split(File.pathSeparator))
            .plus(listOfNotNull(resources?.path))
            .distinct().joinToString(File.pathSeparator)
        val builder = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path,
            "-Dos.name=Linux", "-Duser.home=$home", "-cp", classpath, AppDirectoriesProbe::class.java.name,
        ).redirectErrorStream(true)
        builder.environment().apply {
            remove("XDG_DATA_HOME")
            remove("XDG_CACHE_HOME")
            dataHome?.let { put("XDG_DATA_HOME", it) }
            cacheHome?.let { put("XDG_CACHE_HOME", it) }
        }
        val process = builder.start()
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Directory probe timed out")
            val output = process.inputStream.bufferedReader().readLines()
            assertEquals(expected = 0, actual = process.exitValue(), message = output.joinToString("\n"))
            return output
        } finally {
            process.destroyForcibly()
            process.waitFor()
        }
    }
}

object AppDirectoriesProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        println(appDirectories.dataDir)
        println(appDirectories.cacheDir)
        println(Const.DB_DIR)
        println(Const.DATA_STORE_DIR)
        println(Const.VIDEO_DIR)
        println(Const.FEED_ICON_DIR)
        println(buildScopedStorageName("mediaLibLocation"))
        println(buildScopedStorageName("mediaLibLocationBookmark"))
    }
}
