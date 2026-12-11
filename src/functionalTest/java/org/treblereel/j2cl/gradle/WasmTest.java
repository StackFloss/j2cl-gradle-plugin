package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The WASM backend, with the Binaryen the plugin downloads into TestKit's Gradle user home (once per test run). The
 * tests run in Chrome, which Selenium finds or downloads, as its driver.
 */
class WasmTest {

    @TempDir
    Path projectDir;

    @Test
    void wasmBackendWritesAWasmModule() throws Exception {
        Fixtures.copy("wasm-jsinterop", projectDir);

        BuildResult result = Fixtures.build(projectDir, "j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, result.task(":j2clCompile").getOutcome());
        try (Stream<Path> files = Files.walk(projectDir.resolve("build/j2cl/webapp"))) {
            List<Path> wasm = files.filter(f -> f.toString().endsWith(".wasm")).toList();
            assertFalse(wasm.isEmpty(), "no .wasm file in the webapp directory");
        }
    }

    @Test
    void wasmTestsRunInChrome() throws Exception {
        Fixtures.copy("wasm-simple-test", projectDir);

        BuildResult result = Fixtures.build(projectDir, "j2clTest");

        assertEquals(TaskOutcome.SUCCESS, result.task(":j2clTest").getOutcome());
        assertTrue(result.getOutput().contains("J2CL tests: 1 passed, 0 failed"), result.getOutput());
        String report = Files.readString(projectDir.resolve(
                "build/test-results/j2clTest/TEST-j2clsample.tests.MyTypeTest.xml"));
        assertTrue(report.contains("failures=\"0\""), report);
    }

    @Test
    void wasmTestsOfAMultiProjectBuild() throws Exception {
        Fixtures.copy("wasm-multi-module", projectDir);

        BuildResult result = Fixtures.build(projectDir, ":app:j2clTest", ":app:j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, result.task(":app:j2clTest").getOutcome());
        assertTrue(result.getOutput().contains("J2CL tests: 1 passed, 0 failed"), result.getOutput());
        try (Stream<Path> files = Files.walk(projectDir.resolve("app/build/j2cl/webapp"))) {
            assertTrue(files.anyMatch(f -> f.toString().endsWith(".wasm")), "no .wasm file for the application");
        }
    }
}
