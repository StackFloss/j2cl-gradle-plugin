package org.treblereel.j2cl.plugin.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.StandardLocation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.treblereel.j2cl.plugin.config.BuildConfig;
import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.tools.AptPath;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Annotation processors of a {@link SourceDependency}: where ByteCodeTask finds them and what they can read. */
class ByteCodeTaskProcessorTest {
    @TempDir
    Path directory;

    @AfterEach
    void clearTasks() {
        TaskInput.clearCache();
    }

    @Test
    void declaredProcessorRunsAndReadsModuleResources() throws Exception {
        Path jar = processorJar(false);
        SourceDependency module = module(builder -> builder
                .annotationProcessors(List.of(new AptPath(jar.toFile(), List.of(EchoProcessor.class.getName())))));

        Path output = compile(module, false);

        assertEquals("from resources", Files.readString(output.resolve("echo.txt")));
    }

    @Test
    void compileOnlyProcessorIsFoundThroughItsServiceFile() throws Exception {
        Path jar = processorJar(true);
        SourceDependency module = module(builder -> builder
                .compileClasspath(List.of(jar.toFile()))
                .compileOnlyClasspath(List.of(jar.toFile())));

        Path output = compile(module, false);

        assertEquals("from resources", Files.readString(output.resolve("echo.txt")));
    }

    @Test
    void ignoredProcessorsDoNotRun() throws Exception {
        Path jar = processorJar(true);
        SourceDependency module = module(builder -> builder
                .annotationProcessors(List.of(new AptPath(jar.toFile(), List.of(EchoProcessor.class.getName()))))
                .compileOnlyClasspath(List.of(jar.toFile())));

        Path output = compile(module, true);

        assertFalse(Files.exists(output.resolve("echo.txt")));
    }

    private SourceDependency module(java.util.function.UnaryOperator<SourceDependency.Builder> configure)
            throws IOException {
        Path sources = Files.createDirectories(directory.resolve("src/main/java"));
        Files.writeString(sources.resolve("App.java"), "public class App {}");
        Path resources = Files.createDirectories(directory.resolve("src/main/resources"));
        Files.writeString(resources.resolve("echo.properties"), "from resources");
        return configure.apply(SourceDependency.builder("test", "app", "1")
                .sourceDirs(List.of(sources))
                .resourceDirs(List.of(resources))).build();
    }

    private Path compile(SourceDependency module, boolean ignoreProcessors) {
        BuildConfig config = new BuildConfig(List.of(), List.of(), null, "app.js", directory.resolve("web").toString(),
                "SIMPLE_OPTIMIZATIONS", Map.of(), false, null, false, "ECMASCRIPT_2017", true, "BROWSER", Map.of());
        try (BuildContext context = new BuildContext(directory,
                directory.resolve("build").resolve(BuildContext.CACHE_DIRECTORY), config)) {
            context.setIgnoreAnnotationProcessors(ignoreProcessors);
            return new TurbineCodeTask(module, context, LOG).runTask().join();
        }
    }

    private Path processorJar(boolean withServiceFile) throws IOException {
        Path jar = directory.resolve("processor.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            // The nested processor refers to its enclosing class, so both go in the jar.
            for (Class<?> type : List.of(EchoProcessor.class, ByteCodeTaskProcessorTest.class)) {
                String name = type.getName().replace('.', '/') + ".class";
                zip.putNextEntry(new ZipEntry(name));
                try (var input = type.getClassLoader().getResourceAsStream(name)) {
                    zip.write(Objects.requireNonNull(input).readAllBytes());
                }
                zip.closeEntry();
            }
            if (withServiceFile) {
                zip.putNextEntry(new ZipEntry("META-INF/services/javax.annotation.processing.Processor"));
                zip.write((EchoProcessor.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return jar;
    }

    /** Copies the module resource {@code echo.properties}, found on the processor path, to {@code echo.txt}. */
    public static class EchoProcessor extends AbstractProcessor {
        @Override
        public Set<String> getSupportedAnnotationTypes() { return Set.of("*"); }

        @Override
        public SourceVersion getSupportedSourceVersion() { return SourceVersion.latestSupported(); }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            if (round.processingOver()) return false;
            try {
                String text = processingEnv.getFiler()
                        .getResource(StandardLocation.ANNOTATION_PROCESSOR_PATH, "", "echo.properties").getCharContent(true).toString();
                try (var writer = processingEnv.getFiler()
                        .createResource(StandardLocation.SOURCE_OUTPUT, "", "echo.txt").openWriter()) {
                    writer.write(text);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return false;
        }
    }

    private static final BuildLog LOG = (BuildLog) Proxy.newProxyInstance(BuildLog.class.getClassLoader(),
            new Class<?>[]{BuildLog.class}, (proxy, method, args) -> null);
}
