package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BUNDLE_JAR rebuilds into the same directory (j2clWatch after every change): what didn't change isn't written again,
 * and what the build no longer produces is gone.
 */
class BundleJarRebuildTest {

    @TempDir
    Path projectDir;

    @Test
    void rebuildCopiesOnlyChangesAndDropsDeletedSources() throws Exception {
        Fixtures.copy("hello-world-single", projectDir);
        Files.writeString(projectDir.resolve("build.gradle"), Files.readString(projectDir.resolve("build.gradle")) + """

                j2cl {
                    watch {
                        compilationLevel = 'BUNDLE_JAR'
                    }
                }
                """);
        Path extra = projectDir.resolve("src/main/java/example/helloworldlib/Extra.java");
        Files.writeString(extra, "package example.helloworldlib;\n\nclass Extra {}\n");

        Fixtures.build(projectDir, "j2clWatch");

        Path scriptDir = projectDir.resolve("build/j2cl/webapp/hello-world-single");
        Path sources = scriptDir.resolve("sources");
        assertTrue(Files.exists(sources.resolve("example/helloworldlib/Extra.java")), "Extra's source");
        // A JRE source and the JRE's bundle, which a rebuild must leave alone: same size and time, other bytes
        Path jreSource = firstFile(sources.resolve("java/lang"));
        Path jreBundle = firstFile(scriptDir, "jre");
        mark(jreSource);
        mark(jreBundle);

        Files.delete(extra);
        Fixtures.build(projectDir, "j2clWatch");

        assertFalse(Files.exists(sources.resolve("example/helloworldlib/Extra.java")), "a deleted class's source");
        try (Stream<Path> left = Files.list(sources.resolve("example/helloworldlib"))) {
            assertTrue(left.noneMatch(p -> p.getFileName().toString().startsWith("Extra")), "Extra's source maps");
        }
        assertTrue(Files.exists(sources.resolve("example/helloworldlib/HelloWorld.java")), "the remaining class");
        assertEquals('#', Files.readAllBytes(jreSource)[0], "the unchanged JRE source was written again");
        assertEquals('#', Files.readAllBytes(jreBundle)[0], "the unchanged JRE bundle was written again");
    }

    private static Path firstFile(Path dir) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile).sorted().findFirst().orElseThrow();
        }
    }

    private static Path firstFile(Path dir, String nameContains) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().contains(nameContains)
                    && p.getFileName().toString().endsWith(".bundle.js")).findFirst().orElseThrow();
        }
    }

    /** Replaces the first byte with '#', keeping the file's size and time. */
    private static void mark(Path file) throws Exception {
        FileTime time = Files.getLastModifiedTime(file);
        byte[] bytes = Files.readAllBytes(file);
        bytes[0] = '#';
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, time);
    }
}
