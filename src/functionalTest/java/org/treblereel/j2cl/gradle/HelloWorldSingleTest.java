package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelloWorldSingleTest {

    @TempDir
    Path projectDir;

    @Test
    void advancedOptimizationsProduceTheScriptAndAreUpToDateTheSecondTime() throws Exception {
        Fixtures.copy("hello-world-single", projectDir);

        BuildResult first = Fixtures.build(projectDir, "assemble");

        assertEquals(TaskOutcome.SUCCESS, first.task(":j2clCompile").getOutcome());
        Path script = projectDir.resolve("build/j2cl/webapp/hello-world-single/hello-world-single.js");
        assertTrue(Files.isRegularFile(script), "missing " + script);
        String js = Files.readString(script);
        assertTrue(js.contains("Hello from Java!"), js);

        BuildResult second = Fixtures.build(projectDir, "assemble");
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":j2clCompile").getOutcome());
    }

    @Test
    void bundleJarWritesALoaderScript() throws Exception {
        Fixtures.copy("hello-world-single", projectDir);
        Files.writeString(projectDir.resolve("build.gradle"),
                Files.readString(projectDir.resolve("build.gradle")) + "\nj2cl { compilationLevel = 'BUNDLE_JAR' }\n");

        Fixtures.build(projectDir, "j2clCompile");

        Path script = projectDir.resolve("build/j2cl/webapp/hello-world-single/hello-world-single.js");
        assertTrue(Files.isRegularFile(script), "missing " + script);
    }
}
