package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiProjectTest {

    @TempDir
    Path projectDir;

    @Test
    void appTranspilesItsLibraryFromSourceAndSeesItsChanges() throws Exception {
        Fixtures.copy("hello-world-reactor", projectDir);

        BuildResult first = Fixtures.build(projectDir, ":app:j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, first.task(":app:j2clCompile").getOutcome());
        assertNull(first.task(":lib:j2clCompile"), "a library is not compiled as an application");
        assertNull(first.task(":lib:compileJava"), "J2CL doesn't need the library's JVM classes");
        Path script = projectDir.resolve("app/build/j2cl/webapp/app/app.js");
        assertTrue(Files.readString(script).contains("Hello from Java!"));

        assertEquals(TaskOutcome.UP_TO_DATE,
                Fixtures.build(projectDir, ":app:j2clCompile").task(":app:j2clCompile").getOutcome());

        Path source = projectDir.resolve("lib/src/main/java/example/helloworldlib/HelloWorld.java");
        Files.writeString(source, Files.readString(source).replace("Hello from Java!", "Hello again from Java!"));
        BuildResult third = Fixtures.build(projectDir, ":app:j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, third.task(":app:j2clCompile").getOutcome());
        assertTrue(Files.readString(script).contains("Hello again from Java!"));
    }

    @Test
    void projectWithoutTheLibraryPluginIsReported() throws Exception {
        Fixtures.copy("hello-world-reactor", projectDir);
        Files.writeString(projectDir.resolve("lib/build.gradle"), """
                plugins {
                    id 'java-library'
                }
                dependencies {
                    implementation 'com.google.jsinterop:jsinterop-annotations:2.1.0'
                }
                """);

        BuildResult result = Fixtures.runner(projectDir, ":app:j2clCompile").buildAndFail();

        assertTrue(result.getOutput().contains("Project ':lib' is a runtime dependency"), result.getOutput());
        assertTrue(result.getOutput().contains("org.treblereel.j2cl.library"), result.getOutput());
    }

    @Test
    void processorProjectReadsFilteredAndUpstreamResources() throws Exception {
        Fixtures.copy("annotation-processor-in-reactor", projectDir);

        // Not assemble: Gradle's own javac run of this processor can't see app resources (Maven's could, through
        // target/classes), which has nothing to do with J2CL.
        BuildResult result = Fixtures.build(projectDir, ":app:j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, result.task(":app:j2clCompile").getOutcome());
        String output = allText(projectDir.resolve("app/build/j2cl/webapp"));
        assertTrue(output.contains("filtered main resource"), "filtered app resource");
        assertTrue(output.contains("main version"), "app resource");
        assertTrue(output.contains("res-in-root-dir.txt"), "upstream resource");
        assertFalse(output.contains("${fixture.message}"), "unfiltered app resource");
    }

    private static String allText(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).filter(f -> f.toString().endsWith(".js")).map(f -> {
                try {
                    return Files.readString(f);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).collect(Collectors.joining("\n"));
        }
    }
}
