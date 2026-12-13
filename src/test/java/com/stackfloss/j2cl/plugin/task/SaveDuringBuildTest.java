package com.stackfloss.j2cl.plugin.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.stackfloss.j2cl.plugin.config.BuildConfig;
import com.stackfloss.j2cl.plugin.context.BuildContext;
import com.stackfloss.j2cl.plugin.context.ReactorCacheInvalidation;
import com.stackfloss.j2cl.plugin.log.BuildLog;
import com.stackfloss.j2cl.plugin.model.SourceDependency;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A source saved while a build is running (j2clWatch): the build that started before the save used the old contents,
 * so the next build must rebuild from the new ones rather than take the stage's output as up to date.
 */
class SaveDuringBuildTest {

    @TempDir
    Path directory;

    @AfterEach
    void clearTasks() {
        TaskInput.clearCache();
    }

    @Test
    void rebuildsAStageWhoseSourcesChangedWhileItRan() throws Exception {
        Path sources = Files.createDirectories(directory.resolve("src"));
        Path source = Files.writeString(sources.resolve("App.java"), "v1");
        SourceDependency.Builder module = SourceDependency.builder("test", "app", "1").sourceDirs(List.of(sources));

        // The first build reads the source, and the developer saves it before the stage finishes.
        build(module, () -> Files.writeString(source, "v2"));
        // The second build, started by that save, must not keep the output made from v1.
        Path output = build(module, () -> { });

        assertEquals("v2", Files.readString(output.resolve("App.java")));
    }

    /**
     * One build of a stage that copies the module's source, then runs {@code duringStage} before it finishes. Like
     * {@code J2clCompiler}, each build has its own module and context, and checks the modules before any stage runs.
     */
    private Path build(SourceDependency.Builder builder, IORunnable duringStage) {
        TaskInput.clearCache();
        SourceDependency module = builder.build();
        try (BuildContext context = context()) {
            ReactorCacheInvalidation.invalidate(module, context);
            return new TaskInput(module, context, LOG) {
                public OutputTypes getOutputTypes() { return OutputTypes.BYTECODE; }
                public void process() {
                    try {
                        Files.copy(module.getSourceDirs().get(0).resolve("App.java"), outputPath().resolve("App.java"));
                        duringStage.run();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }.runTask().join();
        }
    }

    private interface IORunnable {
        void run() throws IOException;
    }

    private BuildContext context() {
        BuildConfig config = new BuildConfig(List.of(), List.of(), null, "app.js", directory.resolve("web").toString(),
                "SIMPLE_OPTIMIZATIONS", Map.of(), false, null, false, "ECMASCRIPT_2017", true, "BROWSER", Map.of());
        return new BuildContext(directory, directory.resolve(BuildContext.CACHE_DIRECTORY), config);
    }

    private static final BuildLog LOG = (BuildLog) Proxy.newProxyInstance(BuildLog.class.getClassLoader(),
            new Class<?>[]{BuildLog.class}, (proxy, method, args) -> null);
}
