package org.treblereel.j2cl.plugin.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceDependencyTest {
    @TempDir
    Path directory;

    @Test
    void sourcePathsAreTheExistingSourceAndResourceDirectories() throws Exception {
        Path java = Files.createDirectories(directory.resolve("java"));
        Path generated = directory.resolve("generated");
        Path resources = Files.createDirectories(directory.resolve("resources"));
        SourceDependency module = SourceDependency.builder("g", "a", "1")
                .sourceDirs(List.of(java, generated, java))
                .resourceDirs(List.of(resources))
                .build();

        assertEquals(List.of(java, resources), module.getSourcePaths());
        assertEquals("g-a-1", module.key());
        assertEquals("a-1", SourceDependency.builder("", "a", "1").build().key(), "a project without a group");
        assertTrue(module.isSourceMapped());
    }

    @Test
    void hashFollowsSourcesHashInputsAndFingerprint() throws Exception {
        Path java = Files.createDirectories(directory.resolve("java"));
        Path source = Files.writeString(java.resolve("App.java"), "class App {}");
        Path buildFile = Files.writeString(directory.resolve("build.gradle"), "plugins {}");
        SourceDependency.Builder builder = SourceDependency.builder("g", "a", "1")
                .sourceDirs(List.of(java)).hashInputs(List.of(buildFile));
        String initial = builder.build().getHash();

        assertEquals(initial, builder.build().getHash());
        Files.writeString(source, "class App { int x; }");
        String afterSource = builder.build().getHash();
        assertNotEquals(initial, afterSource);
        Files.writeString(buildFile, "plugins { id 'java' }");
        String afterBuildFile = builder.build().getHash();
        assertNotEquals(afterSource, afterBuildFile);
        assertNotEquals(afterBuildFile, builder.fingerprint("version=2").build().getHash());
    }

    @Test
    void prepareResourcesReplacesThePreviousCopy() throws Exception {
        Path resources = Files.createDirectories(directory.resolve("resources/pkg"));
        Files.writeString(resources.resolve("a.txt"), "a");
        Path output = Files.createDirectories(directory.resolve("out"));
        Files.writeString(output.resolve("stale.txt"), "stale");
        SourceDependency module = SourceDependency.builder("g", "a", "1")
                .resourceDirs(List.of(directory.resolve("resources"), directory.resolve("missing")))
                .build();

        module.prepareResources(output);

        assertEquals("a", Files.readString(output.resolve("pkg/a.txt")));
        assertFalse(Files.exists(output.resolve("stale.txt")));
    }

    @Test
    void dependenciesAreSuppliedLazilyAndEqualityIsByKey() {
        int[] calls = {0};
        JarDependency jar = new JarDependency("g", "lib", "2", directory.resolve("lib.jar").toFile(), List::of);
        SourceDependency module = SourceDependency.builder("g", "a", "1")
                .dependencies(() -> { calls[0]++; return List.of(jar); })
                .build();

        assertEquals(0, calls[0]);
        assertEquals(List.of(jar), List.copyOf(module.getDependencies()));
        assertEquals(module, SourceDependency.builder("g", "a", "1").build());
        assertNotEquals(module, SourceDependency.builder("g", "b", "1").build());
    }
}
