package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code j2clTest} on the test-goal fixtures of the Maven plugin's {@code tests} reactor. */
class J2clTestTaskTest {

    private static final String REPORTS = "build/test-results/j2clTest";

    @TempDir
    Path projectDir;

    @Test
    void passingTestIsReportedAndUpToDateAfterwards() throws Exception {
        Fixtures.copy("simple-htmlunit-test", projectDir);

        BuildResult first = Fixtures.build(projectDir, "j2clTest");

        assertEquals(TaskOutcome.SUCCESS, first.task(":j2clTest").getOutcome());
        assertTrue(first.getOutput().contains("J2CL tests: 1 passed, 0 failed"), first.getOutput());
        String report = report("j2clsample.tests.MyTypeTest");
        assertTrue(report.contains("failures=\"0\""), report);
        assertTrue(report.contains("testOutput : PASSED"), report);
        assertTrue(Files.exists(projectDir.resolve(
                "build/j2cl/test/simple-htmlunit-test/test-j2clsample.tests.MyTypeTest.html")));

        assertEquals(TaskOutcome.UP_TO_DATE, Fixtures.build(projectDir, "j2clTest").task(":j2clTest").getOutcome());
    }

    @Test
    void checkRunsTheTestsAndTheApplicationBuildIsUnaffected() throws Exception {
        Fixtures.copy("simple-htmlunit-test", projectDir);

        BuildResult result = Fixtures.build(projectDir, "check", "j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, result.task(":j2clTest").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":j2clCompile").getOutcome());
        assertEquals(TaskOutcome.SKIPPED, result.task(":test").getOutcome(), "J2CL tests don't run on the JVM");
        // Separate stage caches: a stage's entry belongs to one configuration, and the tests' differs.
        assertTrue(Files.isDirectory(projectDir.resolve("build/j2cl-plugin-cache")));
        assertTrue(Files.isDirectory(projectDir.resolve("build/j2cl-test-cache")));
    }

    @Test
    void failingTestFailsTheBuildWithItsMessage() throws Exception {
        Fixtures.copy("failing-htmlunit-test", projectDir);

        BuildResult result = Fixtures.runner(projectDir, "j2clTest").buildAndFail();

        assertTrue(result.getOutput().contains("J2CL tests failed: j2clsample.tests.MyTypeTest"), result.getOutput());
        String report = report("j2clsample.tests.MyTypeTest");
        assertTrue(report.contains("failures=\"1\""), report);
        assertTrue(report.contains("java.lang.IllegalStateException: Broken"), report);
    }

    @Test
    void testsInSeveralPackagesRunSeparately() throws Exception {
        Fixtures.copy("multiple-test-packages", projectDir);

        BuildResult result = Fixtures.build(projectDir, "j2clTest");

        assertTrue(result.getOutput().contains("J2CL tests: 2 passed, 0 failed"), result.getOutput());
        assertEquals(List.of("TEST-bar.MyTest.xml", "TEST-foo.MyTest.xml"), reports());
    }

    @Test
    void assertionsFollowCheckAssertions() throws Exception {
        Fixtures.copy("java-assertions", projectDir);

        // Armed: checkAssertions defaults to true for tests, and the define tells the test to expect it.
        assertEquals(TaskOutcome.SUCCESS, Fixtures.build(projectDir, "j2clTest").task(":j2clTest").getOutcome());

        // Disarmed, as the Maven fixture's second execution.
        Path buildFile = projectDir.resolve("build.gradle");
        Files.writeString(buildFile, Files.readString(buildFile)
                .replace("defines.put('expect.assertions.armed', 'true')",
                        "defines.put('expect.assertions.armed', 'false')\n    test { checkAssertions = false }"));
        assertEquals(TaskOutcome.SUCCESS, Fixtures.build(projectDir, "j2clTest").task(":j2clTest").getOutcome());
    }

    @Test
    void java17Features() throws Exception {
        Fixtures.copy("java17-features", projectDir);

        BuildResult result = Fixtures.build(projectDir, "j2clTest");

        assertTrue(result.getOutput().contains("J2CL tests: 1 passed, 0 failed"), result.getOutput());
    }

    @Test
    void processorArgumentsReachTheTests() throws Exception {
        Fixtures.copy("annotation-processor-in-reactor-args", projectDir);

        BuildResult result = Fixtures.build(projectDir, ":app:j2clTest");

        assertEquals(TaskOutcome.SUCCESS, result.task(":app:j2clTest").getOutcome());
        assertTrue(result.getOutput().contains("J2CL tests: 1 passed, 0 failed"), result.getOutput());
    }

    private String report(String testClass) throws IOException {
        return Files.readString(projectDir.resolve(REPORTS).resolve("TEST-" + testClass + ".xml"));
    }

    private List<String> reports() throws IOException {
        try (Stream<Path> files = Files.list(projectDir.resolve(REPORTS))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
