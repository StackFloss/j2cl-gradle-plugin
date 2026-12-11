package org.treblereel.j2cl.gradle.worker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything the J2CL worker needs, resolved to plain files and values by {@code J2clCompileTask}. */
public final class CompileRequest {
    public String projectDir;
    public String cacheDir;
    /**
     * Where the stages that depend on this task's own settings go (BuildContext's configuration directory), so
     * that tasks with other settings can share {@link #cacheDir}; null, everything goes to {@link #cacheDir}.
     */
    public String configurationCacheDir;
    /** The descriptor of the project being compiled. */
    public String rootDescriptor;
    /** Ids of the nodes the project depends on directly. */
    public List<String> rootDependencies = new ArrayList<>();
    /** The resolved runtime graph, one node per jar or project. */
    public List<Node> nodes = new ArrayList<>();

    public List<String> extraClasspath = new ArrayList<>();
    public List<String> jsZips = new ArrayList<>();
    public String bootstrapClasspath;
    public String wasmJreJsZip;

    public String initialScriptFilename;
    public String webappDirectory;
    public String compilationLevel;
    public Map<String, String> defines = new LinkedHashMap<>();
    public boolean rewritePolyfills;
    public boolean translationsAuto;
    public String translationsFile;
    public boolean enableSourcemaps;
    public String languageOut;
    public boolean checkAssertions;
    public String env;
    public Map<String, String> annotationProcessorsArgs = new LinkedHashMap<>();
    public String backend;
    public List<String> wasmEntryPoints = new ArrayList<>();

    public String sharedCacheDir;
    public boolean sharedCacheVerify;
    /** j2clWatch: modules with annotation processors are compiled with javac rather than Turbine, as in Maven. */
    public boolean watchMode;
    public int sharedCacheMaxAgeDays = 30;

    /** Set for {@code j2clTest}: the request then compiles and runs the project's tests instead. */
    public Test test;

    public static final class Test {
        /** The junit-processor jar, which turns {@code @J2clTestInput} classes into test suites. */
        public String junitProcessor;
        /** Jars javac reads the processor's emulated JUnit types from (junit-emul, gwttestcase-emul). */
        public List<String> processorClasspath = new ArrayList<>();
        public String webdriver;
        public int timeoutSeconds;
        /** Compile the tests and their pages, but don't run them (Maven's {@code skipTests}). */
        public boolean skipRun;
        /** Where the worker writes a {@link TestResults} file for the task. */
        public String resultsFile;
        /** Where the worker writes JUnit XML reports, one per test class. */
        public String reportsDir;
    }

    public static final class Node {
        public static final String JAR = "jar";
        public static final String PROJECT = "project";

        public String id;
        public String kind;
        public String group;
        public String name;
        public String version;
        public String classifier;
        /** The jar, or the project's {@link ModuleDescriptor}. */
        public String file;
        public String sourcesJar;
        public List<String> dependencies = new ArrayList<>();
    }
}
