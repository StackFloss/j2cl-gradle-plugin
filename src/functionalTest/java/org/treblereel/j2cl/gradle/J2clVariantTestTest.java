package org.treblereel.j2cl.gradle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests per variant (the Maven translation fixture's test executions) and {@code skipTests}. */
class J2clVariantTestTest {

    @TempDir
    Path projectDir;

    @Test
    void eachLocalesTestsRunWithItsTranslations() throws Exception {
        Fixtures.copy("translationsfile", projectDir);

        BuildResult result = Fixtures.build(projectDir, "check", "--info");

        // AppTest compares the translated message with the variant's holder.value define, or checks escaping.
        for (String task : List.of("j2clTest", "j2clTestCz", "j2clTestFrMetaInf", "j2clTestDeJavaPkg",
                "j2clTestCzAuto", "j2clTestEscape")) {
            assertEquals(TaskOutcome.SUCCESS, result.task(":" + task).getOutcome(), task);
            String report = Files.readString(projectDir.resolve("build/test-results").resolve(task)
                    .resolve("TEST-example.test.AppTest.xml"));
            assertTrue(report.contains("failures=\"0\""), task + ": " + report);
        }

        // junit-processor reads only testPlatform and the translations count only for Closure, so the six tasks
        // transpile the tests and their dependencies once.
        for (String module : List.of("translationsfile-unspecified-test", "translationsfile-unspecified",
                "org.treblereel.j2cl-junit-runtime-v20260906-1")) {
            long runs = result.getOutput().lines()
                    .filter(line -> line.strip().endsWith("Starting  task transpiled_js for " + module)).count();
            assertEquals(1, runs, module);
        }
    }

    @Test
    void variantTestsRunOnlyWhenAskedFor() throws Exception {
        Fixtures.copy("translationsfile", projectDir);
        Path buildFile = projectDir.resolve("build.gradle");
        Files.writeString(buildFile, Files.readString(buildFile).replace("tests = true", "tests = false"));

        BuildResult result = Fixtures.build(projectDir, "check");

        assertEquals(TaskOutcome.SUCCESS, result.task(":j2clTest").getOutcome());
        assertEquals(null, result.task(":j2clTestCz"), "check without the variants' tests");
        assertEquals(TaskOutcome.SUCCESS, Fixtures.build(projectDir, "j2clTestCz").task(":j2clTestCz").getOutcome());
    }

    @Test
    void skipTestsCompilesWithoutRunning() throws Exception {
        Fixtures.copy("failing-htmlunit-test", projectDir);

        BuildResult result = Fixtures.build(projectDir, "j2clTest", "-Pj2cl.skipTests");

        assertTrue(result.getOutput().contains("J2CL tests compiled but not run (skipTests): j2clsample.tests.MyTypeTest"),
                result.getOutput());
        assertTrue(Files.exists(projectDir.resolve(
                "build/j2cl/test/failing-htmlunit-test/test-j2clsample.tests.MyTypeTest.html")));
        Path reports = projectDir.resolve("build/test-results/j2clTest");
        if (Files.exists(reports)) {
            try (var files = Files.list(reports)) {
                assertFalse(files.findAny().isPresent(), "no reports");
            }
        }
    }
}
