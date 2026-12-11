package org.treblereel.j2cl.gradle;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.inject.Inject;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.result.DependencyResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.artifacts.result.ResolvedVariantResult;
import org.gradle.api.artifacts.result.UnresolvedDependencyResult;
import org.gradle.api.attributes.Category;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;
import org.treblereel.j2cl.gradle.worker.CompileRequest;
import org.treblereel.j2cl.gradle.worker.Json;
import org.treblereel.j2cl.plugin.tools.BinaryenRunner;
import org.treblereel.j2cl.plugin.tools.JavacInternals;

/**
 * Transpiles the project and everything it depends on at runtime with J2CL, then optimizes or bundles the result with
 * Closure (or Binaryen, for WASM) into {@link #getWebappDirectory()}.
 *
 * <p>The work runs in a separate worker process: J2CL, Closure and their Guava and protobuf stay off Gradle's
 * classpath, and the process gets the javac exports J2CL needs from the command line.
 */
@DisableCachingByDefault(because = "Not yet verified to be relocatable")
public abstract class J2clCompileTask extends DefaultTask {

    // --- The dependency graph ----------------------------------------------------------------------------------

    /** This project's descriptor. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getModuleDescriptor();

    /** The runtime graph from {@code j2clClasspath}, conflicts resolved. */
    @Internal
    public abstract Property<ResolvedComponentResult> getRootComponent();

    /** The jars of the graph's external modules. */
    @Internal
    public abstract ListProperty<ArtifactRef> getJars();

    @Classpath
    public abstract ConfigurableFileCollection getJarFiles();

    /** The descriptors of the graph's projects. */
    @Internal
    public abstract ListProperty<ArtifactRef> getProjectDescriptors();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getProjectDescriptorFiles();

    /** Sources jars of the external modules; resolved for the WASM backend only. */
    @Internal
    public abstract ListProperty<ArtifactRef> getSourcesJars();

    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getSourcesJarFiles();

    // --- Toolchain ---------------------------------------------------------------------------------------------

    /** JRE emulation, jsinterop annotations and base, J2CL's internal annotations and JSpecify. */
    @Classpath
    public abstract ConfigurableFileCollection getExtraClasspath();

    @Classpath
    public abstract ConfigurableFileCollection getBootstrapClasspath();

    /** The bootstrap and JRE JavaScript zips (Closure backend). */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getJsZips();

    /** The JRE's JavaScript zip for the WASM backend. */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getWasmJreJsZip();

    // --- Settings ----------------------------------------------------------------------------------------------

    @Input
    public abstract Property<String> getCompilationLevel();

    @Input
    public abstract Property<String> getBackend();

    @Input
    public abstract Property<String> getInitialScriptFilename();

    @Input
    public abstract MapProperty<String, String> getDefines();

    @Input
    public abstract Property<Boolean> getRewritePolyfills();

    @Input
    public abstract Property<Boolean> getTranslationsAuto();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getTranslationsFile();

    /** XTB files found by {@link #getTranslationsAuto() automatic} lookup. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getXtbFiles();

    @Input
    public abstract Property<Boolean> getEnableSourcemaps();

    @Input
    public abstract Property<String> getLanguageOut();

    @Input
    public abstract Property<Boolean> getCheckAssertions();

    @Input
    public abstract Property<String> getEnv();

    @Input
    public abstract MapProperty<String, String> getAnnotationProcessorsArgs();

    @Input
    public abstract ListProperty<String> getWasmEntryPoints();

    /** Compile modules with annotation processors with javac rather than Turbine, as Maven's watch goal does. */
    @Input
    @Optional
    public abstract Property<Boolean> getWatchMode();

    // --- Outputs and internals ---------------------------------------------------------------------------------

    @OutputDirectory
    public abstract DirectoryProperty getWebappDirectory();

    /** Per-dependency stage cache, reused between builds; not an output of the task. */
    @Internal
    public abstract DirectoryProperty getCacheDirectory();

    /**
     * Where the stages that depend on this task's own settings go, so that tasks with other settings can share
     * {@link #getCacheDirectory()}: the Closure stages, and the modules that run annotation processors (whose options
     * include the defines). Unset, everything goes to the cache directory.
     */
    @Internal
    public abstract DirectoryProperty getConfigurationCacheDirectory();

    @Internal
    public abstract DirectoryProperty getSharedCacheDir();

    @Internal
    public abstract Property<Boolean> getSharedCacheVerify();

    @Internal
    public abstract Property<Integer> getSharedCacheMaxAgeDays();

    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    @Internal
    public abstract Property<String> getWorkerMaxHeapSize();

    /** The JVM the worker runs on. Unset, Gradle's. */
    @Nested
    @Optional
    public abstract Property<JavaLauncher> getJavaLauncher();

    // --- Binaryen (WASM backend) -------------------------------------------------------------------------------

    /** An installed wasm-opt. Unset, Binaryen {@link #getBinaryenVersion()} is downloaded. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getWasmOpt();

    @Input
    public abstract Property<String> getBinaryenVersion();

    @Internal
    public abstract Property<String> getBinaryenDownloadUrl();

    /** Where downloaded Binaryen releases are kept, shared by every build. */
    @Internal
    public abstract DirectoryProperty getBinaryenInstallDirectory();

    /** Gradle's {@code --offline}. */
    @Internal
    public abstract Property<Boolean> getOffline();

    @Inject
    protected abstract WorkerExecutor getWorkerExecutor();

    @Inject
    protected abstract ArchiveOperations getArchiveOperations();

    @Inject
    protected abstract FileSystemOperations getFileSystemOperations();

    @TaskAction
    public void compile() {
        CompileRequest request = request();
        File requestFile = new File(getTemporaryDir(), "request.json");
        Json.write(requestFile.toPath(), request);
        submit(requestFile, "WASM".equalsIgnoreCase(request.backend) ? wasmOpt() : null);
        getWorkerExecutor().await();
        afterWork(request);
    }

    /** Runs after the worker finished without an error. */
    protected void afterWork(CompileRequest request) {
    }

    /** The wasm-opt to run: {@link #getWasmOpt()}, or the downloaded one. */
    private String wasmOpt() {
        if (getWasmOpt().isPresent()) {
            return path(getWasmOpt().get().getAsFile());
        }
        BinaryenInstaller installer = new BinaryenInstaller(getArchiveOperations(), getFileSystemOperations(),
                getLogger());
        return installer.install(getBinaryenInstallDirectory().get().getAsFile().toPath(),
                getBinaryenVersion().get(), getBinaryenDownloadUrl().get(), getOffline().get()).toString();
    }

    private void submit(File requestFile, String wasmOpt) {

        WorkQueue queue = getWorkerExecutor().processIsolation(spec -> spec.forkOptions(fork -> {
            // Process workers start with an empty environment. The pipeline uses temporary files and, unless
            // wasm-opt is set, runs it from the PATH, as the Maven plugin did with the build's environment.
            Map<String, Object> environment = new HashMap<>(System.getenv());
            if (wasmOpt != null) {
                environment.put(BinaryenRunner.WASM_OPT_ENV, wasmOpt);
            }
            fork.setEnvironment(environment);
            fork.jvmArgs(JavacInternals.jvmArgs());
            if (getWorkerMaxHeapSize().isPresent()) {
                fork.setMaxHeapSize(getWorkerMaxHeapSize().get());
            }
            if (getJavaLauncher().isPresent()) {
                fork.setExecutable(getJavaLauncher().get().getExecutablePath().getAsFile());
            }
        }));
        queue.submit(J2clCompileWorkAction.class, parameters -> parameters.getRequest().set(requestFile));
    }

    CompileRequest request() {
        CompileRequest request = new CompileRequest();
        request.projectDir = path(getProjectDirectory().get().getAsFile());
        request.cacheDir = path(getCacheDirectory().get().getAsFile());
        request.configurationCacheDir = getConfigurationCacheDirectory().isPresent()
                ? path(getConfigurationCacheDirectory().get().getAsFile()) : null;
        request.rootDescriptor = path(getModuleDescriptor().get().getAsFile());

        buildGraph(request);

        request.extraClasspath = getExtraClasspath().getFiles().stream().map(J2clCompileTask::path).toList();
        request.jsZips = getJsZips().getFiles().stream().map(J2clCompileTask::path).toList();
        request.bootstrapClasspath = path(getBootstrapClasspath().getSingleFile());
        request.wasmJreJsZip = getWasmJreJsZip().isEmpty() ? null : path(getWasmJreJsZip().getSingleFile());

        request.initialScriptFilename = getInitialScriptFilename().get();
        request.webappDirectory = path(getWebappDirectory().get().getAsFile());
        request.compilationLevel = getCompilationLevel().get();
        request.defines = new LinkedHashMap<>(getDefines().get());
        request.rewritePolyfills = getRewritePolyfills().get();
        request.translationsAuto = getTranslationsAuto().get();
        request.translationsFile = getTranslationsFile().isPresent()
                ? path(getTranslationsFile().get().getAsFile()) : null;
        request.enableSourcemaps = getEnableSourcemaps().get();
        request.languageOut = getLanguageOut().get();
        request.checkAssertions = getCheckAssertions().get();
        request.env = getEnv().get();
        request.annotationProcessorsArgs = new LinkedHashMap<>(getAnnotationProcessorsArgs().get());
        request.backend = getBackend().get();
        request.wasmEntryPoints = new ArrayList<>(getWasmEntryPoints().get());
        request.watchMode = getWatchMode().getOrElse(false);

        if (getSharedCacheDir().isPresent()) {
            request.sharedCacheDir = path(getSharedCacheDir().get().getAsFile());
        }
        request.sharedCacheVerify = getSharedCacheVerify().get();
        request.sharedCacheMaxAgeDays = getSharedCacheMaxAgeDays().get();
        return request;
    }

    /** Fills the request's nodes and root dependencies from the resolved graph. */
    protected void buildGraph(CompileRequest request) {
        GraphBuilder graph = new GraphBuilder(request);
        request.rootDependencies = new ArrayList<>(graph.children(getRootComponent().get()));
    }

    static String path(File file) {
        return file.getAbsolutePath();
    }

    /** Turns Gradle's resolved graph into {@link CompileRequest.Node}s: one per jar and one per project. */
    final class GraphBuilder {
        private final CompileRequest request;
        private final Map<String, List<ArtifactRef>> jars = new HashMap<>();
        private final Map<String, ArtifactRef> descriptors = new HashMap<>();
        private final Map<String, ArtifactRef> sources = new HashMap<>();
        /** Component → the ids of the nodes that stand for it (none for a platform, several for classifiers). */
        private final Map<String, List<String>> expanded = new HashMap<>();
        private final Set<String> inProgress = new HashSet<>();
        private String rootId;

        GraphBuilder(CompileRequest request) {
            this.request = request;
            // The same artifact may come from several resolutions (j2clTest resolves the main and test classpaths).
            for (ArtifactRef ref : getJars().get()) {
                List<ArtifactRef> artifacts = jars.computeIfAbsent(ref.componentId(), k -> new ArrayList<>());
                if (artifacts.stream().noneMatch(known -> known.file().equals(ref.file()))) {
                    artifacts.add(ref);
                }
            }
            getProjectDescriptors().get().forEach(ref -> descriptors.putIfAbsent(ref.componentId(), ref));
            getSourcesJars().get().forEach(ref -> sources.putIfAbsent(ref.componentId(), ref));
        }

        /**
         * The ids of the nodes {@code component} depends on, creating them. Nodes are shared between calls, so the
         * graphs of several resolutions of the same project can be added one after the other.
         */
        Set<String> children(ResolvedComponentResult component) {
            if (rootId == null) {
                rootId = component.getId().getDisplayName();
            }
            Set<String> result = new LinkedHashSet<>();
            for (DependencyResult dependency : component.getDependencies()) {
                if (dependency.isConstraint()) {
                    continue;
                }
                if (dependency instanceof UnresolvedDependencyResult unresolved) {
                    throw new GradleException("Could not resolve " + unresolved.getAttempted().getDisplayName()
                            + " for J2CL", unresolved.getFailure());
                }
                result.addAll(nodesFor(((ResolvedDependencyResult) dependency).getSelected()));
            }
            return result;
        }

        private List<String> nodesFor(ResolvedComponentResult component) {
            ComponentIdentifier id = component.getId();
            String key = id.getDisplayName();
            if (key.equals(rootId)) {
                return List.of();
            }
            List<String> known = expanded.get(key);
            if (known != null) {
                return known;
            }
            if (!inProgress.add(key)) {
                // A cycle through a platform or pom-only module: it contributes nothing itself.
                return List.of();
            }
            try {
                if (id instanceof ProjectComponentIdentifier project) {
                    return projectNode(component, project, key);
                }
                List<ArtifactRef> artifacts = jars.getOrDefault(key, List.of());
                if (id instanceof ModuleComponentIdentifier && !artifacts.isEmpty()) {
                    return jarNodes(component, key, artifacts);
                }
                // A platform or a module without artifacts: its dependencies stand in for it.
                List<String> transparent = new ArrayList<>(children(component));
                expanded.put(key, transparent);
                return transparent;
            } finally {
                inProgress.remove(key);
            }
        }

        private List<String> projectNode(ResolvedComponentResult component, ProjectComponentIdentifier project,
                                         String key) {
            ArtifactRef descriptor = descriptors.get(key);
            if (descriptor == null) {
                if (isPlatform(component)) {
                    List<String> transparent = new ArrayList<>(children(component));
                    expanded.put(key, transparent);
                    return transparent;
                }
                throw new GradleException("Project '" + project.getProjectPath() + "' is a runtime dependency of "
                        + "this J2CL build, so J2CL compiles it from source, but it doesn't apply the "
                        + "'org.treblereel.j2cl.library' plugin. Apply that plugin to it.");
            }
            CompileRequest.Node node = new CompileRequest.Node();
            node.id = key;
            node.kind = CompileRequest.Node.PROJECT;
            node.file = descriptor.file();
            List<String> ids = List.of(node.id);
            expanded.put(key, ids);
            request.nodes.add(node);
            node.dependencies = new ArrayList<>(children(component));
            return ids;
        }

        /** A node for a project built from {@code descriptor}; for the project's own main sources in j2clTest. */
        String projectNode(String id, File descriptor, List<String> dependencies) {
            CompileRequest.Node node = new CompileRequest.Node();
            node.id = id;
            node.kind = CompileRequest.Node.PROJECT;
            node.file = path(descriptor);
            node.dependencies = new ArrayList<>(dependencies);
            request.nodes.add(node);
            return id;
        }

        /** A node for a single jar outside the graph, or the existing one for the same artifact. */
        String jarNode(ArtifactRef artifact) {
            String id = artifact.classifier() == null ? artifact.componentId()
                    : artifact.componentId() + ":" + artifact.classifier();
            if (request.nodes.stream().noneMatch(node -> node.id.equals(id))) {
                CompileRequest.Node node = new CompileRequest.Node();
                node.id = id;
                node.kind = CompileRequest.Node.JAR;
                node.group = artifact.group();
                node.name = artifact.name();
                node.version = artifact.version();
                node.classifier = artifact.classifier();
                node.file = artifact.file();
                request.nodes.add(node);
            }
            return id;
        }

        private List<String> jarNodes(ResolvedComponentResult component, String key, List<ArtifactRef> artifacts) {
            List<CompileRequest.Node> created = new ArrayList<>();
            Set<String> classifiers = new HashSet<>();
            for (ArtifactRef artifact : artifacts) {
                String classifier = artifact.classifier();
                if (!classifiers.add(String.valueOf(classifier))) {
                    // Two artifacts with no recognisable classifier: tell them apart by file name.
                    classifier = Path.of(artifact.file()).getFileName().toString();
                    classifiers.add(classifier);
                }
                CompileRequest.Node node = new CompileRequest.Node();
                node.id = classifier == null ? key : key + ":" + classifier;
                node.kind = CompileRequest.Node.JAR;
                node.group = artifact.group();
                node.name = artifact.name();
                node.version = artifact.version();
                node.classifier = classifier;
                node.file = artifact.file();
                ArtifactRef sourcesJar = sources.get(key);
                node.sourcesJar = sourcesJar == null ? null : sourcesJar.file();
                created.add(node);
            }
            List<String> ids = created.stream().map(node -> node.id).toList();
            expanded.put(key, ids);
            request.nodes.addAll(created);
            List<String> children = new ArrayList<>(children(component));
            created.forEach(node -> node.dependencies = children);
            return ids;
        }

        private boolean isPlatform(ResolvedComponentResult component) {
            for (ResolvedVariantResult variant : component.getVariants()) {
                Category category = variant.getAttributes().getAttribute(Category.CATEGORY_ATTRIBUTE);
                String value = category != null ? category.getName()
                        : variant.getAttributes().keySet().stream()
                        .filter(a -> a.getName().equals(Category.CATEGORY_ATTRIBUTE.getName()))
                        .map(a -> String.valueOf(variant.getAttributes().getAttribute(a)))
                        .findFirst().orElse(null);
                if (Category.REGULAR_PLATFORM.equals(value) || Category.ENFORCED_PLATFORM.equals(value)) {
                    return true;
                }
            }
            return false;
        }
    }
}
