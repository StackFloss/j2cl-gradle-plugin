package org.treblereel.j2cl.gradle;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.gradle.api.GradleException;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;
import org.treblereel.j2cl.gradle.worker.CompileRequest;
import org.treblereel.j2cl.gradle.worker.Json;
import org.treblereel.j2cl.gradle.worker.TestResults;

/**
 * Compiles the project's tests with J2CL and runs them in a browser (HtmlUnit by default), like the Maven plugin's
 * {@code test} goal. Test classes are the ones annotated with {@code @J2clTestInput}. Each test class gets a JUnit
 * XML report in {@link #getReportsDirectory()}; the task fails when one of them fails.
 *
 * <p>The inherited graph is the test classpath ({@code j2clTestClasspath}) and the module descriptor is the test
 * sources'. The project's main sources come in as a module of their own, with the main classpath's graph.
 */
@DisableCachingByDefault(because = "Runs tests in a browser")
public abstract class J2clTestTask extends J2clCompileTask {

    /** The node id of the project's main sources in the request. */
    static final String MAIN_NODE = "main";

    /** The descriptor of the project's main sources. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getMainModuleDescriptor();

    /** The main runtime graph, from {@code j2clClasspath}. */
    @Internal
    public abstract Property<ResolvedComponentResult> getMainRootComponent();

    /** junit-processor, which writes a test suite per {@code @J2clTestInput} class. */
    @Classpath
    public abstract ConfigurableFileCollection getJunitProcessor();

    /** The emulated JUnit jars javac reads while junit-processor runs. */
    @Classpath
    public abstract ConfigurableFileCollection getProcessorClasspath();

    /** Sources of the emulated JUnit (junit-emul, gwttestcase-emul), transpiled with the tests. */
    @Internal
    public abstract ListProperty<ArtifactRef> getEmulSources();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getEmulSourcesFiles();

    @Input
    public abstract Property<String> getWebdriver();

    /** Seconds each test class may run. */
    @Input
    public abstract Property<Integer> getTestTimeout();

    /** Compile the tests and their pages without running them, like Maven's {@code skipTests}. */
    @Input
    public abstract Property<Boolean> getSkipTests();

    /** JUnit XML reports, one per test class. */
    @OutputDirectory
    public abstract DirectoryProperty getReportsDirectory();

    @Override
    protected void buildGraph(CompileRequest request) {
        GraphBuilder graph = new GraphBuilder(request);
        // Main first: its nodes are then reused by the test graph wherever both selected the same component.
        List<String> mainDependencies = new ArrayList<>(graph.children(getMainRootComponent().get()));
        List<String> roots = new ArrayList<>();
        roots.add(graph.projectNode(MAIN_NODE, getMainModuleDescriptor().get().getAsFile(), mainDependencies));
        for (String id : graph.children(getRootComponent().get())) {
            if (!roots.contains(id)) {
                roots.add(id);
            }
        }
        for (ArtifactRef sources : getEmulSources().get()) {
            String id = graph.jarNode(sources);
            if (!roots.contains(id)) {
                roots.add(id);
            }
        }
        request.rootDependencies = roots;
    }

    @Override
    CompileRequest request() {
        CompileRequest request = super.request();
        CompileRequest.Test test = new CompileRequest.Test();
        test.junitProcessor = path(getJunitProcessor().getSingleFile());
        test.processorClasspath = getProcessorClasspath().getFiles().stream().map(J2clCompileTask::path).toList();
        test.webdriver = getWebdriver().get();
        test.timeoutSeconds = getTestTimeout().get();
        test.skipRun = getSkipTests().get();
        test.resultsFile = path(new File(getTemporaryDir(), "results.json"));
        test.reportsDir = path(getReportsDirectory().get().getAsFile());
        request.test = test;
        return request;
    }

    @Override
    protected void afterWork(CompileRequest request) {
        File resultsFile = new File(request.test.resultsFile);
        if (!resultsFile.exists()) {
            return;
        }
        TestResults results = Json.read(resultsFile.toPath(), TestResults.class);
        try {
            Files.delete(resultsFile.toPath());
        } catch (java.io.IOException e) {
            getLogger().debug("Could not delete " + resultsFile, e);
        }
        if (!results.notRun.isEmpty()) {
            getLogger().lifecycle("J2CL tests compiled but not run (skipTests): {}", String.join(", ", results.notRun));
            return;
        }
        if (results.tests.isEmpty()) {
            getLogger().lifecycle("No J2CL tests found (classes annotated with @J2clTestInput).");
            return;
        }
        List<TestResults.Entry> failures = results.failures();
        getLogger().lifecycle("J2CL tests: {} passed, {} failed", results.tests.size() - failures.size(),
                failures.size());
        if (!failures.isEmpty()) {
            throw new GradleException("J2CL tests failed: "
                    + failures.stream().map(f -> f.testClass).collect(Collectors.joining(", "))
                    + ". See the reports in " + getReportsDirectory().get().getAsFile());
        }
    }
}
