package org.treblereel.j2cl.gradle.worker;

import java.util.ArrayList;
import java.util.List;

/**
 * What a project built from source contributes to a J2CL build, written by its {@code j2clModule} task and published
 * through its {@code j2clModuleElements} variant. The compile task of a consuming project reads it, so it never has to
 * reach into another project's model.
 */
public final class ModuleDescriptor {
    public static final String FILE_NAME = "j2cl-module.json";

    public String group;
    public String name;
    public String version;
    /** {@code test} for a project's test sources; null for its main sources. */
    public String classifier;
    /** Java source directories. */
    public List<String> sourceDirs = new ArrayList<>();
    /** Processed resources ({@code processResources}' output). */
    public List<String> resourceDirs = new ArrayList<>();
    /** External jars javac compiles the module against. */
    public List<String> compileClasspath = new ArrayList<>();
    /** Compile-only files (jars of projects included), scanned for annotation processors. */
    public List<String> compileOnlyClasspath = new ArrayList<>();
    /** The {@code annotationProcessor} path, each entry with the processors its service file declares. */
    public List<Processor> annotationProcessorPath = new ArrayList<>();
    /** The module's javac arguments: part of every compiled stage's fingerprint. */
    public List<String> compilerArgs = new ArrayList<>();
    /**
     * A hash of the sources, resources and processor path. It makes the file change whenever they do, so a
     * consuming compile task, which tracks this file, is not up to date after a change in an upstream project.
     */
    public String inputsHash = "";

    public static final class Processor {
        public String file;
        public List<String> processors = new ArrayList<>();

        public Processor() {
        }

        public Processor(String file, List<String> processors) {
            this.file = file;
            this.processors = new ArrayList<>(processors);
        }
    }
}
