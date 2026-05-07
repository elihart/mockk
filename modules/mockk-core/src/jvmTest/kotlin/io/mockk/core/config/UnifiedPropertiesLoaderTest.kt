package io.mockk.core.config

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UnifiedPropertiesLoaderTest {
    @Test
    fun `loadProperties returns empty properties when no file exists`() {
        val properties = UnifiedPropertiesLoader.loadProperties()
        assertTrue(properties.isEmpty, "Properties should be empty when no file exists")
    }

    @Test
    fun `loadProperties returns the same instance across calls`() {
        // loadProperties is called on every mockk() default-argument construction via
        // RestrictMockkConfiguration; the same parsed Properties must be returned without
        // re-reading the classpath.
        val first = UnifiedPropertiesLoader.loadProperties()
        val second = UnifiedPropertiesLoader.loadProperties()
        assertSame(first, second)
    }

    // readFromClasspath() bypasses the cache so these tests can exercise multiple classpath states
    // within one JVM — loadProperties() caches after the first call.

    @Test
    fun `read default config`() {
        writeToClasspath(UnifiedPropertiesLoader.UNIFIED_PROPERTIES_FILE, "name=default")
        try {
            val config = UnifiedPropertiesLoader.readFromClasspath()
            assertEquals(config["name"], "default")
        } finally {
            deleteFromClasspath(UnifiedPropertiesLoader.UNIFIED_PROPERTIES_FILE)
        }
    }

    @Test
    fun `read legacy config`() {
        writeToClasspath(UnifiedPropertiesLoader.LEGACY_PROPERTIES_FILE, "name=legacy")
        try {
            val config = UnifiedPropertiesLoader.readFromClasspath()
            assertEquals(config["name"], "legacy")
        } finally {
            deleteFromClasspath(UnifiedPropertiesLoader.LEGACY_PROPERTIES_FILE)
        }
    }

    @Test
    fun `default config takes precedence over legacy`() {
        writeToClasspath(UnifiedPropertiesLoader.UNIFIED_PROPERTIES_FILE, "name=default")
        writeToClasspath(UnifiedPropertiesLoader.LEGACY_PROPERTIES_FILE, "name=legacy")
        try {
            val config = UnifiedPropertiesLoader.readFromClasspath()
            assertEquals(config["name"], "default")
        } finally {
            deleteFromClasspath(UnifiedPropertiesLoader.UNIFIED_PROPERTIES_FILE)
            deleteFromClasspath(UnifiedPropertiesLoader.LEGACY_PROPERTIES_FILE)
        }
    }

    private fun writeToClasspath(
        path: String,
        content: String,
    ) {
        resolveFromClasspath(path).run {
            parent?.let { Files.createDirectories(it) }
            Files.writeString(this, content)
        }
    }

    private fun deleteFromClasspath(path: String) {
        Files.delete(resolveFromClasspath(path))
    }

    private fun resolveFromClasspath(path: String): Path = getRoot().resolve(path.removePrefix("/"))

    private fun getRoot(): Path = Path.of(javaClass.getResource("/")!!.toURI())
}
