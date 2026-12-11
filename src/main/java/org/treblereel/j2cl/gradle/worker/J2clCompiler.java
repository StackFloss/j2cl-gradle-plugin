package org.treblereel.j2cl.gradle.worker;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.treblereel.j2cl.plugin.config.BuildConfig;
import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.context.ReactorCacheInvalidation;
import org.treblereel.j2cl.plugin.context.SharedCache;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.model.JarDependency;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.task.BundleJarTask;
import org.treblereel.j2cl.plugin.task.FinalTask;
import org.treblereel.j2cl.plugin.task.TaskInput;
import org.treblereel.j2cl.plugin.task.WasmFinalTask;
import org.treblereel.j2cl.plugin.tools.AptPath;
import org.treblereel.j2cl.plugin.tools.JavacInternals;
import org.treblereel.j2cl.plugin.xbt.TranslationsFileConfig;
import org.treblereel.j2cl.plugin.xbt.XtbResolver;

/**
 * Runs a J2CL compilation from a {@link CompileRequest}: the Gradle-free equivalent of the Maven plugin's
 * {@code AbstractJ2clPluginMojo.execute()} and {@code CompileJ2clPluginMojo.process()}.
 */
public final class J2clCompiler {

    private final CompileRequest request;
    private final BuildLog log;
    private final Map<String, CompileRequest.Node> nodes = new LinkedHashMap<>();
    private final Map<String, Dependency> dependencies = new HashMap<>();
    private final Map<String, ModuleDescriptor> descriptors = new TreeMap<>();

    public J2clCompiler(CompileRequest request, BuildLog log) {
        this.request = Objects.requireNonNull(request);
        this.log = Objects.requireNonNull(log);
        request.nodes.forEach(node -> nodes.put(node.id, node));
    }

    public void compile() {
        JavacInternals.openToPlugin();
        // Futures belong to this compilation; results on disk are validated against its configuration.
        TaskInput.clearCache();

        boolean wasm = isWasm();
        BuildConfig config = buildConfig(wasm ? List.of() : files(request.jsZips), request.annotationProcessorsArgs,
                List.of(), request.wasmEntryPoints);
        try (BuildContext context = new BuildContext(projectDir(), Path.of(request.cacheDir), config)) {
            if (request.configurationCacheDir != null) {
                context.setConfigurationDirectory(Path.of(request.configurationCacheDir));
            }
            context.setWatchMode(request.watchMode);
            configureSharedCache(context);
            SourceDependency root = root(context);
            ReactorCacheInvalidation.invalidate(root, context);
            if (wasm) {
                new WasmFinalTask(root, context, log).runTask().join();
            } else if ("BUNDLE_JAR".equalsIgnoreCase(request.compilationLevel)) {
                new BundleJarTask(root, context, log).runTask().join();
            } else {
                new FinalTask(root, context, log).runTask().join();
            }
        }
    }

    boolean isWasm() {
        return "WASM".equalsIgnoreCase(request.backend);
    }

    Path projectDir() {
        return Path.of(request.projectDir);
    }

    /** The request's settings as the pipeline's configuration. */
    BuildConfig buildConfig(List<File> jsZips, Map<String, String> annotationProcessorsArgs,
                            List<AptPath> extraProcessors, List<String> wasmEntryPoints) {
        return new BuildConfig(
                files(request.extraClasspath),
                jsZips,
                file(request.bootstrapClasspath),
                request.initialScriptFilename,
                request.webappDirectory,
                request.compilationLevel,
                new TreeMap<>(request.defines),
                request.rewritePolyfills,
                translations(),
                request.enableSourcemaps,
                request.languageOut,
                request.checkAssertions,
                request.env,
                annotationProcessorsArgs,
                extraProcessors,
                request.backend,
                wasmEntryPoints,
                isWasm() ? file(request.wasmJreJsZip) : null);
    }

    /** The project being compiled, with the build's javac settings applied; its XTB files count toward the Closure stages. */
    SourceDependency root(BuildContext context) {
        List<Path> xtbFiles = XtbResolver.resolveTranslationsFiles(translations(), new TreeMap<>(request.defines),
                projectDir().toFile(), context.getAdditionalXtbSearchPaths(), log).stream().map(File::toPath).toList();
        ModuleDescriptor rootDescriptor = Json.read(Path.of(request.rootDescriptor), ModuleDescriptor.class);
        context.setTranslationFiles(xtbFiles);
        SourceDependency root = sourceDependency(rootDescriptor, request.rootDependencies, List.of());
        context.setCompilerSettings(compilerSettings(root));
        return root;
    }

    TranslationsFileConfig translations() {
        if (!request.translationsAuto && request.translationsFile == null) {
            return null;
        }
        TranslationsFileConfig translations = new TranslationsFileConfig();
        translations.setAuto(request.translationsAuto);
        translations.setFile(request.translationsFile);
        return translations;
    }

    void configureSharedCache(BuildContext context) {
        if (request.sharedCacheDir == null) {
            return;
        }
        SharedCache sharedCache = new SharedCache(Path.of(request.sharedCacheDir), request.sharedCacheVerify,
                request.sharedCacheMaxAgeDays, log);
        sharedCache.prune();
        context.setSharedCache(sharedCache);
        log.info("Shared cache: " + sharedCache.root());
    }

    /** The javac arguments of every project in the build, so changing any of them rebuilds the compiled stages. */
    private String compilerSettings(SourceDependency root) {
        collectDescriptors(root, new LinkedHashSet<>());
        Map<String, List<String>> settings = new TreeMap<>();
        descriptors.forEach((key, descriptor) -> settings.put(key, descriptor.compilerArgs));
        return Json.toJson(settings);
    }

    private void collectDescriptors(Dependency dependency, java.util.Set<String> visited) {
        if (!visited.add(dependency.key())) {
            return;
        }
        for (Dependency child : dependency.getDependencies()) {
            collectDescriptors(child, visited);
        }
    }

    private Dependency dependency(String id) {
        Dependency existing = dependencies.get(id);
        if (existing != null) {
            return existing;
        }
        CompileRequest.Node node = nodes.get(id);
        if (node == null) {
            throw new IllegalStateException("The dependency graph has no node " + id);
        }
        Dependency created = switch (node.kind) {
            case CompileRequest.Node.JAR -> new JarDependency(node.group, node.name, node.version, node.classifier,
                    new File(node.file), () -> resolve(node.dependencies),
                    () -> node.sourcesJar == null ? null : new File(node.sourcesJar));
            case CompileRequest.Node.PROJECT -> sourceDependency(
                    Json.read(Path.of(node.file), ModuleDescriptor.class), node.dependencies, List.of());
            default -> throw new IllegalStateException("Unknown kind of node " + node.id + ": " + node.kind);
        };
        dependencies.put(id, created);
        return created;
    }

    private Collection<Dependency> resolve(List<String> ids) {
        List<Dependency> result = new ArrayList<>();
        for (String id : ids) {
            result.add(dependency(id));
        }
        return result;
    }

    private SourceDependency sourceDependency(ModuleDescriptor descriptor, List<String> dependencyIds,
                                              List<Path> extraHashInputs) {
        List<AptPath> processors = descriptor.annotationProcessorPath.stream()
                .map(p -> new AptPath(new File(p.file), List.copyOf(p.processors)))
                .toList();
        List<Path> hashInputs = new ArrayList<>(extraHashInputs);
        processors.stream().map(p -> p.annotationProcessorFile().toPath()).filter(Files::exists).forEach(hashInputs::add);

        // What isn't a file but changes the module's output: its classpath and processor configuration.
        Map<String, Object> fingerprint = new TreeMap<>();
        fingerprint.put("compileClasspath", descriptor.compileClasspath);
        fingerprint.put("compileOnlyClasspath", descriptor.compileOnlyClasspath);
        fingerprint.put("processors", descriptor.annotationProcessorPath.stream()
                .map(p -> List.of(p.file, String.join(",", p.processors))).toList());
        fingerprint.put("compilerArgs", descriptor.compilerArgs);

        SourceDependency dependency = SourceDependency.builder(descriptor.group, descriptor.name, descriptor.version)
                .classifier(descriptor.classifier)
                .sourceDirs(paths(descriptor.sourceDirs))
                .resourceDirs(paths(descriptor.resourceDirs))
                .dependencies(() -> resolve(dependencyIds))
                .compileClasspath(files(descriptor.compileClasspath))
                .compileOnlyClasspath(files(descriptor.compileOnlyClasspath))
                .annotationProcessors(processors)
                .hashInputs(hashInputs)
                .fingerprint(Json.toJson(fingerprint))
                .build();
        descriptors.put(dependency.key(), descriptor);
        return dependency;
    }

    static List<File> files(List<String> paths) {
        return paths.stream().map(File::new).toList();
    }

    private static List<Path> paths(List<String> paths) {
        return paths.stream().map(Path::of).toList();
    }

    static File file(String path) {
        return path == null ? null : new File(path);
    }
}
