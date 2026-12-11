package org.treblereel.j2cl.plugin.task;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.model.JarDependency;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.tools.AptPath;
import org.treblereel.j2cl.plugin.tools.Javac;

import static org.treblereel.j2cl.plugin.tools.J2CLModuleParser.getSuperSourcePaths;
import static org.treblereel.j2cl.plugin.tools.ServiceFileReader.processorsIn;

public class ByteCodeTask extends TaskInput {

    public static final String APT_RESOURCES = "apt-resources";

    public static final PathMatcher JAVA_SOURCES = withSuffix(".java");
    public static final PathMatcher TURBINE_OUTPUT = filename("output.jar");

    public ByteCodeTask(Dependency dep, BuildContext buildContext, BuildLog logger) {
        super(dep, buildContext, logger);
    }

    public OutputTypes getOutputTypes() {
        return OutputTypes.BYTECODE;
    }

    @Override
    public void process() {
        List<File> extraClasspath = buildContext.getConfig().getExtraClasspath();

        List<Path> superSourcePaths = getSuperSourcePaths(
                input(dependency, OutputTypes.UNZIPPED_DEPENDENCIES).paths());

        TaskOutput self = input(dependency, OutputTypes.STRIPPED_SOURCES).filter(JAVA_SOURCES);

        List<String> sources = self.files().stream()
                .filter(f -> superSourcePaths.stream().noneMatch(f.getSourcePath()::startsWith))
                .map(f -> f.getAbsolutePath().toString())
                .toList();

        List<Dependency> dependencies = getFlattenDependencies();
        Set<String> moduleDependencies = Stream.concat(extraClasspath.stream().map(File::toString),
                        input(dependencies, OutputTypes.BYTECODE)
                                .filter(TURBINE_OUTPUT)
                                .files()
                                .stream()
                                .map(f -> f.getAbsolutePath().toFile().toString()))
                .collect(Collectors.toSet());

        File output = new File(outputPath().toFile(), "output.jar");

        List<String> annotationProcessorJars = new ArrayList<>();
        List<String> annotationProcessorNames = new ArrayList<>();

        if (dependency instanceof SourceDependency source && !buildContext.isIgnoreAnnotationProcessors()) {
            for (AptPath aptPath : source.getAnnotationProcessors()) {
                moduleDependencies.add(aptPath.annotationProcessorFile().getAbsolutePath());
                annotationProcessorJars.add(aptPath.annotationProcessorFile().getAbsolutePath());
                annotationProcessorNames.addAll(aptPath.annotationProcessorName());
            }

            // Processors on the compile-only classpath (Maven's "provided" scope) run too. That classpath already
            // holds their own dependencies, so all of it goes on the processor path once one is found.
            boolean compileOnlyProcessors = false;
            for (File file : source.getCompileOnlyClasspath()) {
                List<String> processors = processorsIn(file);
                if (!processors.isEmpty()) {
                    compileOnlyProcessors = true;
                    annotationProcessorNames.addAll(processors);
                }
            }
            if (compileOnlyProcessors) {
                for (File file : source.getCompileOnlyClasspath()) {
                    String path = file.getAbsolutePath();
                    moduleDependencies.add(path);
                    annotationProcessorJars.add(path);
                }
            }

            if (!annotationProcessorNames.isEmpty()) {
                for (Dependency dep : source.getDependencies()) {
                    if (dep instanceof JarDependency jar && jar.bytecodeJar() != null && jar.bytecodeJar().isFile()) {
                        String depPath = jar.bytecodeJar().getAbsolutePath();
                        moduleDependencies.add(depPath);
                        annotationProcessorJars.add(depPath);
                    }
                }
            }
        }

        List<AptPath> extraAptPaths = buildContext.getConfig().getExtraAnnotationProcessors();
        for (AptPath aptPath : extraAptPaths) {
            moduleDependencies.add(aptPath.annotationProcessorFile().getAbsolutePath());
            annotationProcessorJars.add(aptPath.annotationProcessorFile().getAbsolutePath());
            annotationProcessorNames.addAll(aptPath.annotationProcessorName());
        }

        if (dependency instanceof SourceDependency source) {
            source.prepareResources(getOutputDirectory().resolve(APT_RESOURCES));
        }
        if (!annotationProcessorNames.isEmpty()) {
            List<String> resourcePaths = new ArrayList<>();
            if (dependency instanceof SourceDependency) resourcePaths.add(getOutputDirectory().resolve(APT_RESOURCES).toString());
            for (Dependency dep : dependencies) {
                if (dep instanceof SourceDependency) {
                    for (Path path : input(dep, OutputTypes.BYTECODE).paths()) {
                        resourcePaths.add(path.getParent().resolve(APT_RESOURCES).toString());
                        resourcePaths.add(path.toString());
                    }
                } else if (dep instanceof JarDependency jar && jar.bytecodeJar() != null) {
                    resourcePaths.add(jar.bytecodeJar().getAbsolutePath());
                }
            }
            if (dependency instanceof SourceDependency source) {
                source.getAnnotationProcessorResources().stream().filter(Files::exists)
                        .map(path -> path.toAbsolutePath().toString()).forEach(resourcePaths::add);
            }
            annotationProcessorJars.addAll(0, resourcePaths.stream().distinct().toList());
        }

        List<String> javacOpts = new ArrayList<>();
        buildContext.getConfig().annotationProcessorsArgs().forEach((key, value) ->
                javacOpts.add("-A" + key + "=" + value));

        doCompile(sources, moduleDependencies, annotationProcessorJars,
                annotationProcessorNames, javacOpts, output);

        buildContext.addXtbSearchPath(publishedOutputPath());
    }

    protected void doCompile(List<String> sources, Set<String> moduleDependencies,
                             List<String> annotationProcessorJars,
                             List<String> annotationProcessorNames,
                             List<String> javacOpts, File output) {
        compileWithJavac(sources, annotationProcessorJars,
                annotationProcessorNames, javacOpts, output);
    }

    protected void compileWithJavac(List<String> sources,
                                    List<String> annotationProcessorJars,
                                    List<String> annotationProcessorNames,
                                    List<String> javacOpts, File output) {
        Set<String> classpathSet = new LinkedHashSet<>();

        buildContext.getConfig().getExtraClasspath().forEach(f -> classpathSet.add(f.toString()));

        for (Dependency dep : getFlattenDependencies()) {
            if (dep instanceof JarDependency jarDep && jarDep.bytecodeJar() != null) {
                classpathSet.add(jarDep.bytecodeJar().getAbsolutePath());
            } else {
                input(dep, OutputTypes.BYTECODE).filter(TURBINE_OUTPUT).files()
                        .forEach(f -> classpathSet.add(f.getAbsolutePath().toString()));
            }
        }

        annotationProcessorJars.forEach(classpathSet::add);
        Set<String> processorClasspath = new LinkedHashSet<>(annotationProcessorJars);
        processorClasspath.addAll(classpathSet);

        if (dependency instanceof SourceDependency source) {
            source.getCompileClasspath().forEach(file -> classpathSet.add(file.getAbsolutePath()));
        }

        List<File> classpath = classpathSet.stream().map(File::new).toList();

        List<File> sourcePaths = List.of(getOutputDirectory().resolve(APT_RESOURCES).toFile(),
                input(dependency, OutputTypes.STRIPPED_SOURCES).paths().get(0).toFile());

        File bootstrapClasspath = buildContext.getConfig().getBootstrapClasspath();
        File classOutputDir = outputPath().resolve("classes").toFile();
        classOutputDir.mkdirs();

        try {
            Javac javac = new Javac(logger, outputPath().toFile(), sourcePaths,
                    classpath, classOutputDir, bootstrapClasspath,
                    annotationProcessorNames, javacOpts,
                    processorClasspath.stream().map(File::new).toList());

            if (!javac.compile(sources)) {
                throw new RuntimeException(
                        "Javac compilation failed at dependency " + dependency.key());
            }

            createOutputJar(classOutputDir.toPath(), output);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    protected void createOutputJar(Path classesDir, File outputJar) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(outputJar));
             Stream<Path> files = Files.walk(classesDir)) {
            files
                    .filter(Files::isRegularFile)
                    .forEach(p -> {
                        String entryName = classesDir.relativize(p).toString()
                                .replace(File.separatorChar, '/');
                        try {
                            jos.putNextEntry(new JarEntry(entryName));
                            Files.copy(p, jos);
                            jos.closeEntry();
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        }
    }
}
