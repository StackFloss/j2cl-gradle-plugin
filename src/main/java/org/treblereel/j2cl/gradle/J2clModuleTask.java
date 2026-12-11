package org.treblereel.j2cl.gradle;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.treblereel.j2cl.gradle.worker.Json;
import org.treblereel.j2cl.gradle.worker.ModuleDescriptor;
import org.treblereel.j2cl.plugin.tools.Hashing;
import org.treblereel.j2cl.plugin.tools.ServiceFileReader;

/** Writes the project's {@link ModuleDescriptor}: what a J2CL build needs to transpile it from source. */
@DisableCachingByDefault(because = "Writes a small file of absolute paths")
public abstract class J2clModuleTask extends DefaultTask {

    @Input
    public abstract Property<String> getModuleGroup();

    @Input
    public abstract Property<String> getModuleName();

    @Input
    public abstract Property<String> getModuleVersion();

    /** {@code test} for the test sources; unset for the main sources. */
    @Input
    @Optional
    public abstract Property<String> getModuleClassifier();

    /** Java source directories. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSourceDirs();

    /** Processed resource directories. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getResourceDirs();

    /** External jars on the compile classpath. */
    @Classpath
    public abstract ConfigurableFileCollection getCompileClasspath();

    /** Compile-only jars, projects' included. */
    @Classpath
    public abstract ConfigurableFileCollection getCompileOnlyClasspath();

    @Classpath
    public abstract ConfigurableFileCollection getAnnotationProcessorPath();

    @Input
    public abstract ListProperty<String> getCompilerArgs();

    @OutputFile
    public abstract RegularFileProperty getDescriptor();

    @TaskAction
    public void write() {
        ModuleDescriptor descriptor = new ModuleDescriptor();
        descriptor.group = getModuleGroup().get();
        descriptor.name = getModuleName().get();
        descriptor.version = getModuleVersion().get();
        descriptor.classifier = getModuleClassifier().getOrNull();
        descriptor.sourceDirs = paths(getSourceDirs().getFiles());
        descriptor.resourceDirs = paths(getResourceDirs().getFiles());
        descriptor.compileClasspath = paths(getCompileClasspath().getFiles());
        descriptor.compileOnlyClasspath = paths(getCompileOnlyClasspath().getFiles());
        for (File file : getAnnotationProcessorPath().getFiles()) {
            descriptor.annotationProcessorPath.add(new ModuleDescriptor.Processor(
                    file.getAbsolutePath(), ServiceFileReader.processorsIn(file)));
        }
        descriptor.compilerArgs = new ArrayList<>(getCompilerArgs().get());

        List<Path> hashed = new ArrayList<>();
        for (ConfigurableFileCollection files : List.of(getSourceDirs(), getResourceDirs(),
                getAnnotationProcessorPath(), getCompileOnlyClasspath())) {
            files.getFiles().stream().filter(File::exists).map(File::toPath).forEach(hashed::add);
        }
        descriptor.inputsHash = Hashing.hash(hashed);

        Json.write(getDescriptor().get().getAsFile().toPath(), descriptor);
    }

    private static List<String> paths(Iterable<File> files) {
        List<String> result = new ArrayList<>();
        files.forEach(file -> result.add(file.getAbsolutePath()));
        return result;
    }
}
