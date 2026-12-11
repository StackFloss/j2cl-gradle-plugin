package org.treblereel.j2cl.plugin.context;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.treblereel.j2cl.plugin.model.BuildStatus;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.model.JarDependency;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.task.OutputTypes;
import org.treblereel.j2cl.plugin.tools.Hashing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReactorCacheInvalidationTest {
    @TempDir
    Path directory;

    @Test
    void invalidatesAllConsumersOfSharedLibraryButKeepsIndependentBranch() throws IOException {
        SourceDependency library = module("library");
        SourceDependency left = module("left", library);
        SourceDependency right = module("right", library);
        SourceDependency independent = module("independent");
        SourceDependency app = module("app", left, right, independent);
        Files.writeString(sources(library).resolve("Source.java"), "changed");

        assertEquals(Set.of(library.key(), left.key(), right.key(), app.key()),
                ReactorCacheInvalidation.invalidate(app, cache()));
        for (SourceDependency module : List.of(library, left, right, app)) {
            assertFalse(Files.exists(marker(module)));
        }
        assertTrue(Files.exists(marker(independent)));
    }

    @Test
    void retainsMarkersWhenInputsHaveNotChanged() throws IOException {
        SourceDependency library = module("library");
        SourceDependency app = module("app", library);
        String original = Files.readString(marker(app));

        assertTrue(ReactorCacheInvalidation.invalidate(app, cache()).isEmpty());
        assertEquals(original, Files.readString(marker(app)));
        assertTrue(Files.exists(marker(library)));
    }

    @Test
    void missingDependencyMarkerInvalidatesConsumers() throws IOException {
        SourceDependency library = module("library");
        SourceDependency app = module("app", library);
        Files.delete(marker(library));

        assertEquals(Set.of(library.key(), app.key()), ReactorCacheInvalidation.invalidate(app, cache()));
        assertFalse(Files.exists(marker(app)));
    }

    @Test
    void changedJarInvalidatesJarAndReactorConsumers() throws IOException {
        Path artifact = Files.writeString(directory.resolve("snapshot.jar"), "original");
        JarDependency jar = new JarDependency("test", "lib", "1-SNAPSHOT", artifact.toFile(), List::of);
        SourceDependency app = module("app", jar);
        BuildStatus status = new BuildStatus();
        status.setHash(jar.getHash());
        status.setOutputTypes(Set.of(OutputTypes.TRANSPILED_JS));
        Path jarMarker = cache().resolve(jar.key()).resolve(".success");
        Files.createDirectories(jarMarker.getParent());
        Files.writeString(jarMarker, new Gson().toJson(status));
        assertTrue(ReactorCacheInvalidation.invalidate(app, cache()).isEmpty());
        Files.writeString(artifact, "changed");
        assertEquals(Set.of(jar.key(), app.key()), ReactorCacheInvalidation.invalidate(app, cache()));
        assertFalse(Files.exists(marker(app)));
        assertFalse(Files.exists(jarMarker));
    }

    private Path cache() {
        return directory.resolve("cache");
    }

    private Path marker(Dependency module) {
        return cache().resolve(module.key()).resolve(".success");
    }

    private Path sources(SourceDependency module) {
        return module.getSourceDirs().get(0);
    }

    private SourceDependency module(String name, Dependency... dependencies) throws IOException {
        Path sources = Files.createDirectories(directory.resolve(name));
        Files.writeString(sources.resolve("Source.java"), "original");
        List<Dependency> children = List.of(dependencies);
        SourceDependency module = SourceDependency.builder("test", name, "1")
                .sourceDirs(List.of(sources))
                .dependencies(() -> children)
                .build();
        BuildStatus status = new BuildStatus();
        status.setHash(Hashing.hash(module.getHashPaths()));
        status.setOutputTypes(Set.of(OutputTypes.TRANSPILED_JS));
        Files.createDirectories(marker(module).getParent());
        Files.writeString(marker(module), new Gson().toJson(status));
        return module;
    }
}
