package org.treblereel.j2cl.plugin.model;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.treblereel.j2cl.plugin.tools.AptPath;
import org.treblereel.j2cl.plugin.tools.Hashing;
import org.treblereel.j2cl.plugin.utils.FileUtils;

/**
 * A module built from source in this build: the project the plugin runs in, or another project of a multi-project
 * build. It replaces the Maven plugin's {@code ReactorDependency}. Everything is plain files, so it carries no reference
 * to the build tool's model.
 */
public class SourceDependency implements Dependency {

    private final String groupId;
    private final String artifactId;
    private final String version;
    private final String classifier;
    private final List<Path> sourceDirs;
    private final List<Path> resourceDirs;
    private final Supplier<? extends Collection<Dependency>> dependencies;
    private final List<File> compileClasspath;
    private final List<File> compileOnlyClasspath;
    private final List<AptPath> annotationProcessors;
    private final List<Path> annotationProcessorResources;
    private final List<Path> hashInputs;
    private final String fingerprint;
    // Taken once, at the first getHash(); stages run in parallel, so it is read and set safely
    private volatile String hash;

    private SourceDependency(Builder builder) {
        this.groupId = Objects.requireNonNull(builder.groupId, "groupId");
        this.artifactId = Objects.requireNonNull(builder.artifactId, "artifactId");
        this.version = Objects.requireNonNull(builder.version, "version");
        this.classifier = builder.classifier;
        this.sourceDirs = List.copyOf(builder.sourceDirs);
        this.resourceDirs = List.copyOf(builder.resourceDirs);
        this.dependencies = builder.dependencies;
        this.compileClasspath = List.copyOf(builder.compileClasspath);
        this.compileOnlyClasspath = List.copyOf(builder.compileOnlyClasspath);
        this.annotationProcessors = List.copyOf(builder.annotationProcessors);
        this.annotationProcessorResources = List.copyOf(builder.annotationProcessorResources);
        this.hashInputs = List.copyOf(builder.hashInputs);
        this.fingerprint = builder.fingerprint;
    }

    public static Builder builder(String groupId, String artifactId, String version) {
        return new Builder(groupId, artifactId, version);
    }

    /** The module's direct dependencies, without compile-only ones: the modules J2CL transpiles along with it. */
    @Override
    public Collection<Dependency> getDependencies() {
        return new LinkedHashSet<>(dependencies.get());
    }

    @Override
    public boolean isSourceMapped() {
        return true;
    }

    @Override
    public String key() {
        // A Gradle project may have no group; its key then starts with the project name, not with "-".
        String key = groupId.isEmpty()
                ? String.format("%s-%s", artifactId, version)
                : String.format("%s-%s-%s", groupId, artifactId, version);
        // The test sources of a module, like Maven's test-jar: "<key>-test".
        return classifier == null ? key : key + "-" + classifier;
    }

    @Override
    public String groupId() {
        return groupId;
    }

    @Override
    public String artifactId() {
        return artifactId;
    }

    @Override
    public String version() {
        return version;
    }

    /** Java source directories, generated ones included. */
    public List<Path> getSourceDirs() {
        return sourceDirs;
    }

    public List<Path> getResourceDirs() {
        return resourceDirs;
    }

    /** The source and resource directories that exist: everything copied in as this module's input. */
    public List<Path> getSourcePaths() {
        List<Path> result = new ArrayList<>();
        for (Path path : sourceDirs) {
            if (Files.exists(path) && !result.contains(path)) result.add(path);
        }
        for (Path path : resourceDirs) {
            if (Files.exists(path) && !result.contains(path)) result.add(path);
        }
        return result;
    }

    /** Files javac compiles this module against, besides the dependencies' own outputs (Maven: non-test scopes). */
    public List<File> getCompileClasspath() {
        return compileClasspath;
    }

    /**
     * Files on the compile classpath but not the runtime one (Maven's {@code provided} scope). Annotation processors
     * found here are run; the files are never transpiled.
     */
    public List<File> getCompileOnlyClasspath() {
        return compileOnlyClasspath;
    }

    /** Annotation processors declared for this module (Gradle's {@code annotationProcessor} configuration). */
    public List<AptPath> getAnnotationProcessors() {
        return annotationProcessors;
    }

    /** Jars and directories whose resources the annotation processors may read, beyond this module's own. */
    public List<Path> getAnnotationProcessorResources() {
        return annotationProcessorResources;
    }

    /** Copies this module's resources to {@code output}, where javac's annotation processors find them. */
    public void prepareResources(Path output) {
        try {
            FileUtils.deleteDirectoryRecursive(output);
            Files.createDirectories(output);
            for (Path dir : resourceDirs) {
                if (Files.isDirectory(dir)) {
                    FileUtils.copyDirectory(dir, output);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to prepare APT resources for " + key(), e);
        }
    }

    public List<Path> getHashPaths() {
        List<Path> result = new ArrayList<>(getSourcePaths());
        hashInputs.stream().filter(Files::exists).forEach(result::add);
        annotationProcessorResources.stream().filter(Files::isRegularFile).forEach(result::add);
        return result.stream().distinct().toList();
    }

    /**
     * The hash of the module's inputs as they were at the first call, returned unchanged by every later one.
     *
     * <p>Stages record this hash in their success markers, and the next build skips a stage whose marker matches. It
     * must therefore describe the files as they were before any stage read them: a hash taken when a stage finished
     * would include a file saved while it ran (j2clWatch), so the next build would take output made from the old
     * contents as up to date. {@code ReactorCacheInvalidation} makes the first call, before any stage runs. A save during
     * the build then costs at most one more rebuild, never a stale output.
     *
     * <p>So an instance describes one build: create a new one for each build.
     */
    @Override
    public String getHash() {
        String result = hash;
        if (result == null) {
            synchronized (this) {
                result = hash;
                if (result == null) {
                    result = computeHash();
                    hash = result;
                }
            }
        }
        return result;
    }

    private String computeHash() {
        String inputs = Hashing.hash(getHashPaths());
        if (fingerprint.isEmpty()) return inputs;
        return inputs + com.google.common.hash.Hashing.sha256().hashString(fingerprint, StandardCharsets.UTF_8);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof SourceDependency that)) return false;
        return key().equals(that.key());
    }

    @Override
    public int hashCode() {
        return key().hashCode();
    }

    @Override
    public String toString() {
        return "SourceDependency[" + key() + "]";
    }

    public static final class Builder {
        private final String groupId;
        private final String artifactId;
        private final String version;
        private String classifier;
        private final List<Path> sourceDirs = new ArrayList<>();
        private final List<Path> resourceDirs = new ArrayList<>();
        private Supplier<? extends Collection<Dependency>> dependencies = List::of;
        private final List<File> compileClasspath = new ArrayList<>();
        private final List<File> compileOnlyClasspath = new ArrayList<>();
        private final List<AptPath> annotationProcessors = new ArrayList<>();
        private final List<Path> annotationProcessorResources = new ArrayList<>();
        private final List<Path> hashInputs = new ArrayList<>();
        private String fingerprint = "";

        private Builder(String groupId, String artifactId, String version) {
            this.groupId = groupId;
            this.artifactId = artifactId;
            this.version = version;
        }

        /** Tells apart other sources of the same module, e.g. {@code test}; null for the main sources. */
        public Builder classifier(String classifier) {
            this.classifier = classifier == null || classifier.isEmpty() ? null : classifier;
            return this;
        }

        public Builder sourceDirs(Collection<Path> dirs) {
            sourceDirs.addAll(dirs);
            return this;
        }

        public Builder resourceDirs(Collection<Path> dirs) {
            resourceDirs.addAll(dirs);
            return this;
        }

        public Builder dependencies(Supplier<? extends Collection<Dependency>> dependencies) {
            this.dependencies = Objects.requireNonNull(dependencies);
            return this;
        }

        public Builder compileClasspath(Collection<File> files) {
            compileClasspath.addAll(files);
            return this;
        }

        public Builder compileOnlyClasspath(Collection<File> files) {
            compileOnlyClasspath.addAll(files);
            return this;
        }

        public Builder annotationProcessors(Collection<AptPath> processors) {
            annotationProcessors.addAll(processors);
            return this;
        }

        public Builder annotationProcessorResources(Collection<Path> paths) {
            annotationProcessorResources.addAll(paths);
            return this;
        }

        /** Extra files whose contents decide whether the module is rebuilt, e.g. its build script. */
        public Builder hashInputs(Collection<Path> paths) {
            hashInputs.addAll(paths);
            return this;
        }

        /** Settings that aren't files but change the module's output, e.g. resource filtering properties. */
        public Builder fingerprint(String fingerprint) {
            this.fingerprint = Objects.requireNonNull(fingerprint);
            return this;
        }

        public SourceDependency build() {
            return new SourceDependency(this);
        }
    }
}
