package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The build-goal fixtures of the Maven plugin's {@code tests} reactor, converted to Gradle builds. */
class MavenFixturesTest {

    @TempDir
    Path projectDir;

    @Test
    void multiModuleApplication() throws Exception {
        String output = compile("multi-module-application", ":application:j2clCompile", "application");

        assertTrue(output.contains("Hello from Module Two!"), "module2, transpiled from source");
        assertTrue(output.contains("Hello from Module One!"), "module1, a dependency of module2");
        assertTrue(output.contains("'TEST'") || output.contains("\"TEST\""), "the holder.value define");
        // Public resources go next to the initial script, as in Maven.
        Path webapp = projectDir.resolve("application/build/j2cl/webapp/application");
        assertTrue(Files.exists(webapp.resolve("index.html")), "public/ in the Java sources");
        assertTrue(Files.exists(webapp.resolve("index2.html")), "public/ in the resources");
    }

    @Test
    void aChangedModuleRebuildsOnlyItsOwnAndItsConsumersCacheEntries() throws Exception {
        compile("multi-module-application", ":application:j2clCompile", "application");
        Path cache = projectDir.resolve("application/build/j2cl-plugin-cache");
        Map<String, FileTime> before = lastModified(cache);
        String prefix = "org.treblereel.j2cl.plugin.tests-";
        assertTrue(before.keySet().containsAll(Set.of(prefix + "module1-1.0", prefix + "module2-1.0",
                prefix + "application-1.0", "com.google.elemental2-elemental2-dom-1.4.0")), before.toString());

        Path source = projectDir.resolve("module1/src/main/java/org/treblereel/j2cl/plugin/ModuleOne.java");
        Files.writeString(source, Files.readString(source).replace("Hello from Module One!", "Module One again!"));
        BuildResult second = Fixtures.build(projectDir, ":application:j2clCompile");

        assertEquals(TaskOutcome.SUCCESS, second.task(":application:j2clCompile").getOutcome());
        assertTrue(javaScript(projectDir.resolve("application/build/j2cl/webapp")).contains("Module One again!"));
        Map<String, FileTime> after = lastModified(cache);
        Set<String> rebuilt = before.keySet().stream()
                .filter(key -> !before.get(key).equals(after.get(key)))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(Set.of(prefix + "module1-1.0", prefix + "module2-1.0", prefix + "application-1.0"), rebuilt);
    }

    @Test
    void re2jProject() throws Exception {
        String output = compile("re2j-project", ":j2clCompile", ".");

        assertTrue(output.contains("Hello from RE2J project!"));
    }

    @Test
    void elemental2Project() throws Exception {
        compile("elemental2-project", ":j2clCompile", ".");
    }

    @Test
    void gwtIsDroppedButAProjectProvidingItsTypesIsKept() throws Exception {
        String output = compile("dependency-replacements", ":app:j2clCompile", "app");

        assertTrue(output.contains("onModuleLoad"), "the app");
        assertTrue(output.contains("com.google.gwt.core.client.EntryPoint"), "the project's EntryPoint");
        assertFalse(output.contains("com.google.gwt.user."), "gwt-user is not transpiled");
    }

    @Test
    void processorReceivesDefinesAndProcessorArguments() throws Exception {
        String output = compile("annotation-processor-in-reactor-args", ":app:j2clCompile", "app");

        assertTrue(output.contains("my-option"), "annotationProcessorsArgs");
        assertTrue(output.contains("'fr'") || output.contains("\"fr\""), "goog.LOCALE from defines");
    }

    @Test
    void java17Features() throws Exception {
        String output = compile("java17-features", ":j2clCompile", ".");

        assertTrue(output.contains("SealedClasses"));
        assertTrue(output.contains("RecordFeatures"));
    }

    @Test
    void oneCompilationPerLocale() throws Exception {
        Fixtures.copy("single-module-xtb", projectDir);

        BuildResult result = Fixtures.build(projectDir, "assemble");

        for (String task : List.of(":j2clCompile", ":j2clCompileEs", ":j2clCompileDe", ":j2clCompileFr")) {
            assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome(), task);
        }
        Map<String, String> messages = Map.of(
                "webapp", "Hello, World!",
                "webapp-es", "Hola, Mundo!",
                "webapp-de", "Hallo, Welt!",
                "webapp-fr", "Bonjour, le Monde !");
        for (Map.Entry<String, String> locale : messages.entrySet()) {
            Path webapp = projectDir.resolve("build/j2cl").resolve(locale.getKey());
            assertTrue(Files.exists(webapp.resolve("app.js")), webapp + "/app.js");
            assertTrue(Files.exists(webapp.resolve("index.html")), webapp + "/index.html");
            String output = javaScript(webapp);
            assertTrue(output.contains(locale.getValue()), locale.getKey() + ": " + locale.getValue());
            messages.values().stream().filter(other -> !other.equals(locale.getValue())).forEach(other ->
                    assertFalse(output.contains(other), locale.getKey() + " has " + other));
        }

        // A changed translation is picked up.
        Path german = projectDir.resolve("messages_de.xtb");
        Files.writeString(german, Files.readString(german).replace("Hallo, Welt!", "Hallo, Erde!"));
        BuildResult second = Fixtures.build(projectDir, "assemble");
        assertEquals(TaskOutcome.SUCCESS, second.task(":j2clCompileDe").getOutcome());
        // The other variants rerun too (translationsAuto tracks every XTB file); j2clCompile has no translations.
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":j2clCompile").getOutcome());
        assertTrue(javaScript(projectDir.resolve("build/j2cl/webapp-de")).contains("Hallo, Erde!"));

        // The variants share j2clCompile's transpiled modules (none runs annotation processors) and keep only
        // their Closure stages.
        try (Stream<Path> files = Files.walk(projectDir.resolve("build/j2cl-variants-cache"))) {
            List<String> transpiled = files.filter(Files::isDirectory)
                    .map(dir -> dir.getFileName().toString())
                    .filter(name -> name.equals("transpiled_js") || name.equals("bytecode")).toList();
            assertTrue(transpiled.isEmpty(), "transpiled stages in the variants' caches: " + transpiled);
        }

        // A source change reaches every locale, though only one of them transpiled it.
        Path app = projectDir.resolve("src/main/java/example/app/App.java");
        Files.writeString(app, Files.readString(app).replace("    private App() {",
                "    public static String build() {\n        return \"second build\";\n    }\n\n    private App() {"));
        Fixtures.build(projectDir, "assemble");
        for (String webapp : messages.keySet()) {
            assertTrue(javaScript(projectDir.resolve("build/j2cl").resolve(webapp)).contains("second build"), webapp);
        }
    }

    /** Builds {@code task} with the configuration cache and returns the compiled JavaScript in the project's webapp. */
    private String compile(String fixture, String task, String project) throws IOException {
        Fixtures.copy(fixture, projectDir);

        BuildResult result = Fixtures.build(projectDir, task);

        assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome());
        assertTrue(result.getOutput().contains("Configuration cache entry stored"), result.getOutput());
        return javaScript(projectDir.resolve(project).resolve("build/j2cl/webapp"));
    }

    /** The newest modification time of the files of each cache entry, by entry. */
    private static Map<String, FileTime> lastModified(Path cache) throws IOException {
        Map<String, FileTime> times = new TreeMap<>();
        try (Stream<Path> entries = Files.list(cache)) {
            for (Path entry : (Iterable<Path>) entries::iterator) {
                try (Stream<Path> files = Files.walk(entry)) {
                    FileTime newest = files.filter(Files::isRegularFile).map(f -> {
                        try {
                            return Files.getLastModifiedTime(f);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }).max(Comparator.naturalOrder()).orElse(FileTime.fromMillis(0));
                    times.put(entry.getFileName().toString(), newest);
                }
            }
        }
        return times;
    }

    private static String javaScript(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).filter(f -> f.toString().endsWith(".js"))
                    // The copies of the original sources, kept for source maps.
                    .filter(f -> !dir.relativize(f).toString().contains("sources/")).map(f -> {
                try {
                    return Files.readString(f);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).collect(Collectors.joining("\n"));
        }
    }
}
