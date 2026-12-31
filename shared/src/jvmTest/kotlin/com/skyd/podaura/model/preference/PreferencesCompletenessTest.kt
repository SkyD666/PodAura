package com.skyd.podaura.model.preference

import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals

class PreferencesCompletenessTest {

    @Test
    fun allConcretePreferenceObjectsExceptAcceptTermsAreRegistered() {
        val discovered = discoverConcretePreferenceObjects()
        assertEquals(
            expected = discovered - AcceptTermsPreference,
            actual = preferences.toSet(),
        )
    }

    private fun discoverConcretePreferenceObjects(): Set<BasePreference<*>> {
        val packagePrefix = "com/skyd/podaura/model/preference/"
        val classLoader = BasePreference::class.java.classLoader
        val location = BasePreference::class.java.protectionDomain.codeSource.location.toURI()
        val rootPath = Path.of(location)

        val classNames = if (Files.isDirectory(rootPath)) {
            val prefDir = rootPath.resolve(packagePrefix)
            Files.walk(prefDir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) && it.toString().endsWith(".class") }
                    .map { rootPath.relativize(it).toString() }
                    .toList()
            }
        } else {
            JarFile(rootPath.toFile()).use { jar ->
                jar.entries().asSequence()
                    .map { it.name }
                    .filter { it.startsWith(packagePrefix) && it.endsWith(".class") }
                    .toList()
            }
        }

        return classNames.mapNotNull { relativePath ->
            val className = relativePath
                .removeSuffix(".class")
                .replace('/', '.')
                .replace('\\', '.')
            if ('$' in className) {
                return@mapNotNull null
            }
            val clazz = Class.forName(className, false, classLoader)
            if (Modifier.isAbstract(clazz.modifiers) ||
                !BasePreference::class.java.isAssignableFrom(clazz)
            ) {
                return@mapNotNull null
            }
            val instanceField = clazz.declaredFields.firstOrNull { field ->
                field.name == "INSTANCE" && Modifier.isStatic(field.modifiers)
            } ?: return@mapNotNull null
            instanceField.get(null) as BasePreference<*>
        }.toSet()
    }
}
