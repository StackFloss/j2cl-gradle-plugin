package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code j2clWatch} without {@code --continuous}, which TestKit can't drive: the settings and caches. The loop itself
 * is Gradle's continuous build.
 */
class J2clWatchTest {

    @TempDir
    Path projectDir;

    @Test
    void compilesWithTheWatchSettingsInItsOwnCache() throws Exception {
        Fixtures.copy("hello-world-reactor", projectDir);
        Files.writeString(projectDir.resolve("app/build.gradle"), """

                j2cl {
                    watch {
                        compilationLevel = 'BUNDLE_JAR'
                    }
                }
                """, java.nio.file.StandardOpenOption.APPEND);

        BuildResult result = Fixtures.build(projectDir, ":app:j2clWatch");

        assertEquals(TaskOutcome.SUCCESS, result.task(":app:j2clWatch").getOutcome());
        assertTrue(result.getOutput().contains("--continuous"), "the hint to run it continuously");
        Path webapp = projectDir.resolve("app/build/j2cl/webapp/app");
        // BUNDLE_JAR: one bundle per module, the library's included.
        try (var files = Files.list(webapp)) {
            assertTrue(files.anyMatch(f -> f.getFileName().toString().contains("lib-1.0.bundle.js")));
        }
        assertTrue(Files.isDirectory(projectDir.resolve("app/build/j2cl-watch-cache")));
        assertTrue(Files.notExists(projectDir.resolve("app/build/j2cl-plugin-cache")), "j2clCompile's cache");
    }
}
