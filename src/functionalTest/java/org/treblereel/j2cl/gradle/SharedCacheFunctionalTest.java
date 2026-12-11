package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Builds with {@code sharedCacheDir} set, so the libraries' stages come from the machine-wide cache. */
class SharedCacheFunctionalTest {

    @TempDir
    Path projectDir;

    @TempDir
    Path sharedCache;

    /**
     * A library's bundle lives in the shared cache, not under the build's cache directory: the BUNDLE_JAR loader still
     * copies it next to itself and loads it (else the page fails at the first class that needs the library).
     */
    @Test
    void bundleJarLoadsTheLibraryBundlesFromTheSharedCache() throws Exception {
        Fixtures.copy("hello-world-single", projectDir);
        Files.writeString(projectDir.resolve("build.gradle"), Files.readString(projectDir.resolve("build.gradle")) + """

                dependencies {
                    implementation 'com.google.jsinterop:base:1.1.0'
                }
                j2cl {
                    compilationLevel = 'BUNDLE_JAR'
                    sharedCacheDir = file('%s')
                }
                """.formatted(sharedCache.toString().replace('\\', '/')));

        Fixtures.build(projectDir, "j2clCompile");

        try (Stream<Path> shared = Files.walk(sharedCache)) {
            assertTrue(shared.anyMatch(p -> p.getFileName().toString().endsWith(".bundle.js")),
                    "no library bundle in the shared cache");
        }
        Path scriptDir = projectDir.resolve("build/j2cl/webapp/hello-world-single");
        String loader = Files.readString(scriptDir.resolve("hello-world-single.js"));
        List<String> libraryBundles;
        try (Stream<Path> files = Files.list(scriptDir)) {
            libraryBundles = files.map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".bundle.js") && name.contains("jsinterop"))
                    .toList();
        }
        assertFalse(libraryBundles.isEmpty(), "no jsinterop bundle next to the loader: " + loader);
        for (String bundle : libraryBundles) {
            assertTrue(loader.contains('"' + bundle + '"'), bundle + " not loaded by " + loader);
        }
    }
}
