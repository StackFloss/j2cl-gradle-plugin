package com.stackfloss.j2cl.plugin.context;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.stackfloss.j2cl.plugin.model.BuildStatus;
import com.stackfloss.j2cl.plugin.model.Dependency;
import com.stackfloss.j2cl.plugin.task.TaskInput;

/** Invalidates changed inputs and their consumers before a cached root task can return. */
public final class ReactorCacheInvalidation {
    private ReactorCacheInvalidation() {
    }

    public static Set<String> invalidate(Dependency root, Path outputDirectory) {
        return invalidate(root, outputDirectory, dependency -> false);
    }

    /**
     * Invalidates a build's modules; dependencies in the shared cache are keyed by their contents, so never stale.
     * With a {@link BuildContext#getConfigurationDirectory() configuration directory}, each directory is checked
     * against its own markers: another build may have brought the output directory's up to date already.
     */
    public static Set<String> invalidate(Dependency root, BuildContext buildContext) {
        Set<String> dirty = new LinkedHashSet<>(invalidate(root, buildContext.getOutputDirectory(),
                buildContext::isShared));
        Path configuration = buildContext.getConfigurationDirectory();
        if (configuration != null && !configuration.equals(buildContext.getOutputDirectory())) {
            dirty.addAll(invalidate(root, configuration, buildContext::isShared));
        }
        return Set.copyOf(dirty);
    }

    private static Set<String> invalidate(Dependency root, Path outputDirectory, Predicate<Dependency> shared) {
        Map<String, Dependency> modules = new LinkedHashMap<>();
        Map<String, Set<String>> consumers = new HashMap<>();
        collect(root, modules, consumers);

        Set<String> dirty = new LinkedHashSet<>();
        for (Dependency module : modules.values()) {
            if (!shared.test(module) && hasChanged(module, outputDirectory)) {
                markConsumers(module.key(), consumers, dirty);
            }
        }
        for (String key : dirty) {
            TaskInput.clearCacheForDependency(key);
            try {
                Files.deleteIfExists(outputDirectory.resolve(key).resolve(".success"));
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to invalidate the cached build of project " + key, e);
            }
        }
        return Set.copyOf(dirty);
    }

    private static void collect(Dependency module, Map<String, Dependency> modules,
                                Map<String, Set<String>> consumers) {
        if (modules.putIfAbsent(module.key(), module) != null) {
            return;
        }
        for (Dependency dependency : module.getDependencies()) {
            consumers.computeIfAbsent(dependency.key(), key -> new LinkedHashSet<>()).add(module.key());
            collect(dependency, modules, consumers);
        }
    }

    private static boolean hasChanged(Dependency module, Path outputDirectory) {
        // First, even for a module with no marker: this takes its hash before any stage reads its sources, so the
        // markers this build writes describe the sources it used (SourceDependency.getHash()).
        String hash = module.getHash();
        Path marker = outputDirectory.resolve(module.key()).resolve(".success");
        if (!Files.isRegularFile(marker)) {
            return true;
        }
        try {
            BuildStatus status = new Gson().fromJson(Files.readString(marker), BuildStatus.class);
            return status == null || status.getHash() == null || status.getOutputTypes() == null
                    || !status.getHash().equals(hash);
        } catch (JsonParseException e) {
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the cache marker " + marker, e);
        }
    }

    private static void markConsumers(String key, Map<String, Set<String>> consumers, Set<String> dirty) {
        if (dirty.add(key)) {
            for (String consumer : consumers.getOrDefault(key, Set.of())) {
                markConsumers(consumer, consumers, dirty);
            }
        }
    }
}
