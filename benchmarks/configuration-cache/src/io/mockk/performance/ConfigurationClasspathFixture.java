package io.mockk.performance;

import io.mockk.core.config.PropertiesLoader;
import io.mockk.core.config.UnifiedPropertiesLoader;
import org.robolectric.internal.bytecode.ClassInstrumentor;
import org.robolectric.internal.bytecode.InstrumentationConfiguration;
import org.robolectric.internal.bytecode.SandboxClassLoader;
import org.robolectric.internal.bytecode.UrlResourceProvider;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** Real resource discovery on a small, controlled classpath, without an Android runner. */
final class ConfigurationClasspathFixture implements AutoCloseable {
    private final Path directory;
    private final URLClassLoader loader;
    private PropertiesLoader propertiesLoader;

    ConfigurationClasspathFixture(String lookup, boolean bind) throws Exception {
        directory = Files.createTempDirectory("mockk-classpath-validation-");
        URL[] urls = new URL[26];
        for (int index = 0; index < 24; index++) {
            Path jar = directory.resolve("dependency-" + index + ".jar");
            writeJar(jar, "fixture/marker-" + index, "marker");
            urls[index] = jar.toUri().toURL();
        }
        Path configuration = directory.resolve("configuration.jar");
        writeJar(configuration, lookup.endsWith("missing") ? "fixture/missing" : "mockk.properties",
                contents(lookup.endsWith("large"), false));
        urls[24] = configuration.toUri().toURL();
        urls[25] = UnifiedPropertiesLoader.class.getProtectionDomain().getCodeSource().getLocation();
        loader = createLoader(urls, lookup);
        if (bind) bindLoader();
    }

    static URLClassLoader createLoader(URL[] urls, String lookup) {
        ClassLoader parent = PropertiesLoader.class.getClassLoader();
        if (parent.getResource("mockk.properties") != null || parent.getResource("io/mockk/settings.properties") != null) {
            throw new AssertionError("Parent resources must not shadow the controlled configuration");
        }
        if (lookup.startsWith("sandbox")) {
            InstrumentationConfiguration policy = new InstrumentationConfiguration.Builder()
                    .doNotAcquireClass(PropertiesLoader.class)
                    .doNotAcquirePackage("kotlin.")
                    .doNotInstrumentPackage("io.mockk.")
                    .build();
            return new SandboxClassLoader(parent, policy, new UrlResourceProvider(urls), new ClassInstrumentor());
        } else {
            return new URLClassLoader(urls, parent) {
                @Override
                protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    String target = UnifiedPropertiesLoader.class.getName();
                    if (!name.equals(target) && !name.startsWith(target + "$")) return super.loadClass(name, resolve);
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) loaded = findClass(name);
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            };
        }
    }

    PropertiesLoader bindLoader() throws Exception {
        if (propertiesLoader == null) {
            Class<?> implementation = loader.loadClass(UnifiedPropertiesLoader.class.getName());
            if (implementation.getClassLoader() != loader) throw new AssertionError("Fixture must define its own loader object");
            propertiesLoader = (PropertiesLoader) implementation.getField("INSTANCE").get(null);
        }
        return propertiesLoader;
    }

    PropertiesLoader propertiesLoader() {
        return propertiesLoader;
    }

    static String contents(boolean large, boolean alternate) {
        StringBuilder text = new StringBuilder("relaxed=false\nmockk.throwExceptionOnBadMock=")
                .append(alternate ? "true" : "false").append('\n');
        if (large) {
            for (int index = 0; index < 200; index++) {
                text.append("benchmark.key.").append(index).append("=value-").append(index).append('\n');
            }
        }
        return text.toString();
    }

    private static void writeJar(Path path, String entry, String contents) throws IOException {
        try (JarOutputStream stream = new JarOutputStream(Files.newOutputStream(path))) {
            stream.putNextEntry(new JarEntry(entry));
            stream.write(contents.getBytes(StandardCharsets.ISO_8859_1));
            stream.closeEntry();
        }
    }

    @Override
    public void close() throws IOException {
        loader.close();
        try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
        }
    }
}
