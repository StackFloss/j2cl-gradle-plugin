package org.treblereel.j2cl.plugin.model;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.treblereel.j2cl.plugin.tools.Hashing;

/** A binary dependency: a jar from a repository. Its own dependencies are supplied lazily by the build tool. */
public class JarDependency implements Dependency {

    private final String groupId;
    private final String artifactId;
    private final String version;
    private final String classifier;
    private final File jar;
    private final Supplier<? extends Collection<Dependency>> dependencies;
    private final Supplier<File> sourcesJar;

    public JarDependency(String groupId, String artifactId, String version, File jar,
                         Supplier<? extends Collection<Dependency>> dependencies) {
        this(groupId, artifactId, version, null, jar, dependencies, () -> null);
    }

    /**
     * @param classifier   the artifact classifier, or null
     * @param dependencies this jar's direct dependencies
     * @param sourcesJar   the matching {@code sources} jar, or a supplier of null if there is none. The WASM backend
     *                     reads it when a jar contains no {@code .java} files.
     */
    public JarDependency(String groupId, String artifactId, String version, String classifier, File jar,
                         Supplier<? extends Collection<Dependency>> dependencies, Supplier<File> sourcesJar) {
        this.groupId = Objects.requireNonNull(groupId, "groupId");
        this.artifactId = Objects.requireNonNull(artifactId, "artifactId");
        this.version = Objects.requireNonNull(version, "version");
        this.classifier = classifier;
        this.jar = jar;
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies");
        this.sourcesJar = Objects.requireNonNull(sourcesJar, "sourcesJar");
    }

    @Override
    public Collection<Dependency> getDependencies() {
        return List.copyOf(dependencies.get());
    }

    @Override
    public boolean isSourceMapped() {
        return false;
    }

    @Override
    public String key() {
        if (classifier != null && !classifier.isEmpty()) {
            return String.format("%s-%s-%s-%s", groupId, artifactId, version, classifier);
        }
        return String.format("%s-%s-%s", groupId, artifactId, version);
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

    public String classifier() {
        return classifier;
    }

    public File bytecodeJar() {
        return jar;
    }

    /** The matching {@code sources} jar, or null. */
    public File sourcesJar() {
        return sourcesJar.get();
    }

    @Override
    public String getHash() {
        return Hashing.hash(List.of(bytecodeJar().toPath()));
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof JarDependency that)) return false;
        return key().equals(that.key()) && Objects.equals(jar, that.jar);
    }

    @Override
    public int hashCode() {
        return key().hashCode();
    }

    @Override
    public String toString() {
        return "JarDependency[" + key() + "]";
    }
}
