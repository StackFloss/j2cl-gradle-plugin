package org.treblereel.j2cl.plugin.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.treblereel.j2cl.plugin.config.BuildConfig;
import org.treblereel.j2cl.plugin.config.ConfigurationFingerprint;
import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.SourceDependency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ConfigurationCacheTest {
    @TempDir
    Path directory;

    @Test
    void rebuildsClosureOnlyAndSupportsSwitchingBackToEarlierConfiguration() throws IOException {
        AtomicInteger javaRuns = new AtomicInteger();
        AtomicInteger closureRuns = new AtomicInteger();
        run("ADVANCED_OPTIMIZATIONS", javaRuns, closureRuns);
        run("SIMPLE_OPTIMIZATIONS", javaRuns, closureRuns);
        run("SIMPLE_OPTIMIZATIONS", javaRuns, closureRuns);
        run("ADVANCED_OPTIMIZATIONS", javaRuns, closureRuns);
        assertEquals(1, javaRuns.get());
        assertEquals(3, closureRuns.get());
    }

    @Test
    void republishesOptimizedAppAfterBundlePipelineOverwroteWebapp() throws IOException {
        AtomicInteger javaRuns = new AtomicInteger();
        AtomicInteger outputRuns = new AtomicInteger();
        run("ADVANCED_OPTIMIZATIONS", javaRuns, outputRuns, OutputTypes.FINAL_TASK);
        run("BUNDLE_JAR", javaRuns, outputRuns, OutputTypes.BUNDLED_JS_APP);
        run("ADVANCED_OPTIMIZATIONS", javaRuns, outputRuns, OutputTypes.FINAL_TASK);
        assertEquals(1, javaRuns.get());
        assertEquals(3, outputRuns.get());
    }

    @Test
    void mapOrderingDoesNotInvalidateCache() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("a", true);
        first.put("b", "value");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("b", "value");
        second.put("a", true);
        assertEquals(hash(config("SIMPLE_OPTIMIZATIONS", first, Map.of()), OutputTypes.FINAL_TASK),
                hash(config("SIMPLE_OPTIMIZATIONS", second, Map.of()), OutputTypes.FINAL_TASK));
    }

    @Test
    void definesInvalidateClosureStagesButNotTranspilingWithoutProcessors() {
        BuildConfig first = config("ADVANCED_OPTIMIZATIONS", Map.of("flag", true), Map.of());
        BuildConfig second = config("ADVANCED_OPTIMIZATIONS", Map.of("flag", false), Map.of());
        for (OutputTypes type : List.of(OutputTypes.UNZIPPED_DEPENDENCIES, OutputTypes.STRIPPED_SOURCES,
                OutputTypes.BYTECODE, OutputTypes.TRANSPILED_JS, OutputTypes.TRANSPILED_WASM)) {
            assertEquals(hash(first, type), hash(second, type));
        }
        for (OutputTypes type : List.of(OutputTypes.OPTIMIZED_JS, OutputTypes.FINAL_TASK)) {
            assertNotEquals(hash(first, type), hash(second, type));
        }
    }

    @Test
    void processorArgumentsCountForModulesThatRunProcessorsAndTheirConsumers() {
        // Defines are processor arguments too.
        BuildConfig first = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "fr"), Map.of());
        BuildConfig second = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "de"), Map.of());
        SourceDependency plain = SourceDependency.builder("test", "plain", "1").dependencies(List::of).build();
        SourceDependency processed = SourceDependency.builder("test", "processed", "1")
                .annotationProcessors(List.of(new org.treblereel.j2cl.plugin.tools.AptPath(
                        directory.resolve("processor.jar").toFile(), List.of("example.Processor"))))
                .dependencies(List::of)
                .build();
        SourceDependency consumer = SourceDependency.builder("test", "consumer", "1")
                .dependencies(() -> List.of(processed)).build();
        try (BuildContext a = context(first); BuildContext b = context(second)) {
            for (OutputTypes type : List.of(OutputTypes.BYTECODE, OutputTypes.TRANSPILED_JS)) {
                assertEquals(a.stageConfigurationHash(plain, type), b.stageConfigurationHash(plain, type));
                assertNotEquals(a.stageConfigurationHash(processed, type), b.stageConfigurationHash(processed, type));
                assertNotEquals(a.stageConfigurationHash(consumer, type), b.stageConfigurationHash(consumer, type));
            }
            assertEquals(a.stageConfigurationHash(processed, OutputTypes.STRIPPED_SOURCES),
                    b.stageConfigurationHash(processed, OutputTypes.STRIPPED_SOURCES));
        }
    }

    @Test
    void configurationDirectoryHoldsTheStagesThatDependOnTheSettings() {
        SourceDependency plain = SourceDependency.builder("test", "plain", "1").dependencies(List::of).build();
        SourceDependency processed = SourceDependency.builder("test", "processed", "1")
                .annotationProcessors(List.of(new org.treblereel.j2cl.plugin.tools.AptPath(
                        directory.resolve("processor.jar").toFile(), List.of("example.Processor"))))
                .dependencies(List::of)
                .build();
        try (BuildContext context = context(config("BUNDLE_JAR", Map.of("flag", true), Map.of()))) {
            // processor.jar doesn't exist: its processor is taken to read every argument, the define included.
            Path shared = context.getOutputDirectory();
            assertEquals(shared, context.stageRoot(plain, OutputTypes.BUNDLED_JS), "unset: one directory");
            Path own = directory.resolve("variant");
            context.setConfigurationDirectory(own);
            assertEquals(shared, context.stageRoot(plain, OutputTypes.TRANSPILED_JS));
            assertEquals(own, context.stageRoot(plain, OutputTypes.BUNDLED_JS));
            assertEquals(shared, context.stageRoot(processed, OutputTypes.STRIPPED_SOURCES));
            assertEquals(own, context.stageRoot(processed, OutputTypes.BYTECODE));
            assertEquals(own.resolve("test-processed-1").resolve("transpiled_js"),
                    context.stagePath(processed, OutputTypes.TRANSPILED_JS));
        }
    }

    @Test
    void onlyTheOptionsTheProcessorsDeclareCount() throws IOException {
        // Like junit-processor, which declares nothing but testPlatform.
        java.io.File testing = processor("TestingProcessor", "testPlatform");
        java.io.File localized = processor("LocalizedProcessor", "goog.LOCALE");
        SourceDependency tests = SourceDependency.builder("test", "tests", "1")
                .annotationProcessors(List.of(new org.treblereel.j2cl.plugin.tools.AptPath(testing, List.of())))
                .dependencies(List::of).build();
        SourceDependency messages = SourceDependency.builder("test", "messages", "1")
                .annotationProcessors(List.of(new org.treblereel.j2cl.plugin.tools.AptPath(localized, List.of())))
                .dependencies(List::of).build();
        SourceDependency consumer = SourceDependency.builder("test", "consumer", "1")
                .dependencies(() -> List.of(messages)).build();
        BuildConfig fr = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "fr"), Map.of("testPlatform", "CLOSURE"));
        BuildConfig de = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "de"), Map.of("testPlatform", "CLOSURE"));
        BuildConfig wasm = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "fr"), Map.of("testPlatform", "WASM"));
        Path variant = directory.resolve("variant");
        try (BuildContext a = context(fr); BuildContext b = context(de); BuildContext c = context(wasm)) {
            a.setConfigurationDirectory(variant);
            for (OutputTypes type : List.of(OutputTypes.BYTECODE, OutputTypes.TRANSPILED_JS)) {
                assertEquals(a.stageConfigurationHash(tests, type), b.stageConfigurationHash(tests, type));
                assertNotEquals(a.stageConfigurationHash(tests, type), c.stageConfigurationHash(tests, type));
                assertNotEquals(a.stageConfigurationHash(messages, type), b.stageConfigurationHash(messages, type));
                assertNotEquals(a.stageConfigurationHash(consumer, type), b.stageConfigurationHash(consumer, type));
                // The stages that don't read a define stay where the other variants find them.
                assertEquals(a.getOutputDirectory(), a.stageRoot(tests, type));
                assertEquals(variant, a.stageRoot(messages, type));
                assertEquals(variant, a.stageRoot(consumer, type));
            }
        }
    }

    /** A processor in its own directory, with its service file, declaring the given options. */
    private java.io.File processor(String name, String option) throws IOException {
        Path root = directory.resolve(name);
        Path source = root.resolve("src/example/" + name + ".java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
                package example;
                @javax.annotation.processing.SupportedOptions("%s")
                @javax.annotation.processing.SupportedAnnotationTypes("*")
                public class %s extends javax.annotation.processing.AbstractProcessor {
                    public boolean process(java.util.Set<? extends javax.lang.model.element.TypeElement> types,
                            javax.annotation.processing.RoundEnvironment round) {
                        return false;
                    }
                }
                """.formatted(option, name));
        Path classes = root.resolve("classes");
        int status = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString());
        assertEquals(0, status);
        Path service = classes.resolve("META-INF/services/javax.annotation.processing.Processor");
        Files.createDirectories(service.getParent());
        Files.writeString(service, "example." + name + "\n");
        return classes.toFile();
    }

    private BuildContext context(BuildConfig config) {
        return new BuildContext(directory, directory.resolve(BuildContext.CACHE_DIRECTORY), config);
    }

    @Test
    void explicitProcessorArgumentsOverrideDefinesWithoutChangingClosureDefines() {
        Map<String, Object> defines = Map.of("goog.LOCALE", "fr", "feature.enabled", true, "limit", 42);
        Map<String, String> arguments = Map.of("goog.LOCALE", "de", "processor.only", "value");
        BuildConfig config = config("ADVANCED_OPTIMIZATIONS", defines, arguments);
        assertEquals(Map.of("goog.LOCALE", "de", "feature.enabled", "true", "limit", "42", "processor.only", "value"),
                config.annotationProcessorsArgs());
        assertEquals(defines, config.defines());
        assertEquals(Map.of("goog.LOCALE", "de", "processor.only", "value"), arguments);
    }

    @Test
    void overriddenDefineDoesNotInvalidateJavaButStillInvalidatesClosure() {
        BuildConfig first = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "fr"), Map.of("goog.LOCALE", "de"));
        BuildConfig second = config("ADVANCED_OPTIMIZATIONS", Map.of("goog.LOCALE", "es"), Map.of("goog.LOCALE", "de"));
        assertEquals(hash(first, OutputTypes.BYTECODE), hash(second, OutputTypes.BYTECODE));
        assertEquals(hash(first, OutputTypes.TRANSPILED_JS), hash(second, OutputTypes.TRANSPILED_JS));
        assertEquals(ConfigurationFingerprint.processorArguments(first.annotationProcessorsArgs()),
                ConfigurationFingerprint.processorArguments(second.annotationProcessorsArgs()));
        assertNotEquals(hash(first, OutputTypes.OPTIMIZED_JS), hash(second, OutputTypes.OPTIMIZED_JS));
    }

    private String hash(BuildConfig config, OutputTypes type) {
        return ConfigurationFingerprint.hash(config, type, "compiler");
    }

    private BuildConfig config(String level, Map<String, Object> defines, Map<String, String> processors) {
        return new BuildConfig(List.of(), List.of(), null, "app.js", directory.resolve("web").toString(),
                level, defines, false, null, false, "ECMASCRIPT_2017", true, "BROWSER", processors);
    }

    private void run(String level, AtomicInteger javaRuns, AtomicInteger closureRuns) throws IOException {
        run(level, javaRuns, closureRuns, OutputTypes.OPTIMIZED_JS);
    }

    private void run(String level, AtomicInteger javaRuns, AtomicInteger closureRuns, OutputTypes outputType)
            throws IOException {
        TaskInput.clearCache();
        Path source = directory.resolve("source.txt");
        Files.writeString(source, "unchanged");
        // The module's only hash input is source.txt (the Maven test overrode getHashPaths() to the same effect).
        SourceDependency dependency = SourceDependency.builder("test", "app", "1")
                .hashInputs(List.of(source))
                .build();
        try (BuildContext context = new BuildContext(directory, directory.resolve(BuildContext.CACHE_DIRECTORY),
                config(level, Map.of(), Map.of()))) {
            TaskInput javaTask = new TaskInput(dependency, context, LOG) {
                public OutputTypes getOutputTypes() { return OutputTypes.TRANSPILED_JS; }
                public void process() { javaRuns.incrementAndGet(); }
            };
            new TaskInput(dependency, context, LOG) {
                public OutputTypes getOutputTypes() { return outputType; }
                public void process() {
                    javaTask.runTask().join();
                    closureRuns.incrementAndGet();
                }
            }.runTask().join();
        }
    }

    private static final BuildLog LOG = new BuildLog() {
        public void debug(String message) { }
        public void info(String message) { }
        public void warn(String message) { }
        public void warn(String message, Throwable cause) { }
        public void warn(Throwable cause) { }
        public void error(String message) { }
        public void error(String message, Throwable cause) { }
        public void error(Throwable cause) { }
    };
}
