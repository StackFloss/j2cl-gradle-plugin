package org.treblereel.j2cl.gradle;

import java.util.List;
import java.util.Map;

import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.ArtifactCollection;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.DependencyScopeConfiguration;
import org.gradle.api.artifacts.ResolvableConfiguration;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.attributes.AttributeContainer;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.DocsType;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.attributes.Usage;
import org.gradle.api.attributes.java.TargetJvmEnvironment;
import org.gradle.api.file.ConfigurableFileTree;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.plugins.BasePlugin;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.language.base.plugins.LifecycleBasePlugin;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;
import org.treblereel.j2cl.plugin.Versions;
import org.treblereel.j2cl.plugin.context.BuildContext;

/**
 * {@code org.treblereel.j2cl}: compiles the project's application with J2CL ({@code j2clCompile}, run by
 * {@code assemble}) and runs its J2CL tests ({@code j2clTest}, run by {@code check}). It applies {@code org.treblereel.j2cl.library}; every other project the application depends on at
 * runtime applies that one too.
 */
public class J2clPlugin implements Plugin<Project> {

    public static final String EXTENSION = "j2cl";
    public static final String COMPILE_TASK = "j2clCompile";
    /** The runtime classpath J2CL transpiles: {@code implementation} and {@code runtimeOnly}, with replacements. */
    public static final String CLASSPATH = "j2clClasspath";
    public static final String TEST_TASK = "j2clTest";
    public static final String TEST_MODULE_TASK = "j2clTestModule";
    /** The test runtime classpath J2CL transpiles: {@code testImplementation} and {@code testRuntimeOnly}. */
    public static final String TEST_CLASSPATH = "j2clTestClasspath";
    static final String TEST_CACHE_DIRECTORY = "j2cl-test-cache";
    public static final String WATCH_TASK = "j2clWatch";
    static final String WATCH_CACHE_DIRECTORY = "j2cl-watch-cache";
    /** The variants' stage caches, one directory each. */
    static final String VARIANTS_CACHE_DIRECTORY = "j2cl-variants-cache";
    /** The variants' test stage caches, one directory each. */
    static final String VARIANTS_TEST_CACHE_DIRECTORY = "j2cl-variants-test-cache";
    /** Downloaded Binaryen releases, under the Gradle user home. */
    static final String BINARYEN_DIRECTORY = "caches/j2cl/binaryen";

    /** Maven plugin defaults: dependencies that are replaced by a J2CL-compatible one, or dropped. */
    static final Map<String, String> DEFAULT_SUBSTITUTIONS = Map.of(
            "com.google.jsinterop:base", "org.kie.j2cl.tools.jsinterop:jsinterop-base:1.1.1");
    static final List<String> DEFAULT_EXCLUSIONS = List.of(
            "org.gwtproject:gwt-user", "org.gwtproject:gwt-dev", "org.gwtproject:gwt-servlet",
            "com.google.gwt:gwt-user", "com.google.gwt:gwt-dev", "com.google.gwt:gwt-servlet");

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(J2clLibraryPlugin.class);
        J2clExtension extension = project.getExtensions().create(EXTENSION, J2clExtension.class);
        setConventions(project, extension);
        Provider<Boolean> wasm = extension.getBackend().map(backend -> "WASM".equalsIgnoreCase(backend));

        NamedDomainObjectProvider<ResolvableConfiguration> classpath = j2clClasspath(project, CLASSPATH,
                "The runtime classpath that J2CL transpiles.",
                JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, JavaPlugin.RUNTIME_ONLY_CONFIGURATION_NAME);

        // Toolchain, one configuration per role so each file can be picked out.
        Provider<String> jre = project.provider(() -> (wasm.get() ? extension.getJreWasm() : extension.getJre()).get());
        Provider<List<String>> extraClasspath = project.provider(() -> List.of(
                jre.get(),
                extension.getJsinteropAnnotations().get(),
                extension.getInternalAnnotations().get(),
                extension.getJsinteropBase().get(),
                extension.getJspecify().get()));
        Provider<List<String>> bootstrap = project.provider(() -> List.of(
                (wasm.get() ? extension.getBootstrapClasspathWasm() : extension.getBootstrapClasspath()).get()));
        Provider<List<String>> jsZips = project.provider(() -> wasm.get() ? List.<String>of()
                : List.of(extension.getBootstrapJsZip().get(), extension.getJreJsZip().get()));
        Provider<List<String>> wasmJreJsZip = project.provider(() -> wasm.get()
                ? List.of(extension.getJreWasmJsZip().get()) : List.<String>of());

        NamedDomainObjectProvider<ResolvableConfiguration> extraClasspathFiles =
                toolchain(project, "j2clExtraClasspath", extraClasspath);
        NamedDomainObjectProvider<ResolvableConfiguration> bootstrapFiles =
                toolchain(project, "j2clBootstrapClasspath", bootstrap);
        NamedDomainObjectProvider<ResolvableConfiguration> jsZipFiles = toolchain(project, "j2clJsZips", jsZips);
        NamedDomainObjectProvider<ResolvableConfiguration> wasmJreJsZipFiles =
                toolchain(project, "j2clWasmJreJsZip", wasmJreJsZip);

        TaskProvider<J2clModuleTask> moduleTask = project.getTasks()
                .named(J2clLibraryPlugin.MODULE_TASK, J2clModuleTask.class);

        // The application's graph, toolchain and settings: j2clCompile, its variants and j2clWatch.
        Action<J2clCompileTask> application = task -> {
            task.setGroup("j2cl");
            task.getModuleDescriptor().set(moduleTask.flatMap(J2clModuleTask::getDescriptor));
            task.getRootComponent().set(classpath.get().getIncoming().getResolutionResult().getRootComponent());
            addGraph(project, task, classpath.get(), wasm);
            task.getExtraClasspath().from(extraClasspathFiles);
            task.getBootstrapClasspath().from(bootstrapFiles);
            task.getJsZips().from(jsZipFiles);
            task.getWasmJreJsZip().from(wasmJreJsZipFiles);
            configureSettings(project, task, extension);
        };

        TaskProvider<J2clCompileTask> compile = project.getTasks().register(COMPILE_TASK, J2clCompileTask.class, task -> {
            application.execute(task);
            task.setDescription("Compiles the application to JavaScript or WebAssembly with J2CL.");
            task.getCacheDirectory().set(project.getLayout().getBuildDirectory().dir(BuildContext.CACHE_DIRECTORY));
        });

        project.getTasks().named(BasePlugin.ASSEMBLE_TASK_NAME, assemble -> assemble.dependsOn(compile));

        extension.getVariants().all(variant -> {
            variant.getTests().convention(false);
            String taskName = COMPILE_TASK + capitalize(variant.getName());
            TaskProvider<J2clCompileTask> variantCompile = project.getTasks().register(taskName,
                    J2clCompileTask.class, task -> {
                        application.execute(task);
                        task.setDescription("Compiles the application's '" + variant.getName() + "' variant.");
                        configureVariant(project, task, extension, variant);
                    });
            project.getTasks().named(BasePlugin.ASSEMBLE_TASK_NAME, assemble -> assemble.dependsOn(variantCompile));
        });

        // Gradle's continuous build is the watch loop: it reruns the task when any input changes, the sources of
        // every project in the graph included, and the stage cache keeps each run to the changed modules.
        J2clWatchOptions watch = extension.getWatch();
        project.getTasks().register(WATCH_TASK, J2clCompileTask.class, task -> {
            application.execute(task);
            task.setDescription("Compiles the application for development: run it with --continuous (-t).");
            task.getCompilationLevel().set(watch.getCompilationLevel().orElse(extension.getCompilationLevel()));
            task.getEnableSourcemaps().set(watch.getEnableSourcemaps());
            task.getCheckAssertions().set(true);
            task.getWatchMode().set(true);
            // Not j2clCompile's cache: a stage's entry belongs to one configuration, and this one differs.
            task.getCacheDirectory().set(project.getLayout().getBuildDirectory().dir(WATCH_CACHE_DIRECTORY));
            boolean continuous = project.getGradle().getStartParameter().isContinuous();
            task.doLast("hint", t -> {
                if (!continuous) {
                    t.getLogger().lifecycle("Run './gradlew {} --continuous' to recompile on every change.",
                            WATCH_TASK);
                }
            });
        });

        registerTest(project, extension, wasm, classpath, jre, bootstrapFiles, wasmJreJsZipFiles);
    }

    /**
     * {@code j2clTest}: the test sources are described by {@code j2clTestModule} and transpiled with the test classpath;
     * the J2CL JUnit artifacts are added to {@code testCompileOnly}, so javac compiles the tests as well.
     */
    private static void registerTest(Project project, J2clExtension extension, Provider<Boolean> wasm,
                                     NamedDomainObjectProvider<ResolvableConfiguration> classpath,
                                     Provider<String> jre,
                                     NamedDomainObjectProvider<ResolvableConfiguration> bootstrapFiles,
                                     NamedDomainObjectProvider<ResolvableConfiguration> wasmJreJsZipFiles) {
        J2clTestOptions options = extension.getTest();
        SourceSet test = project.getExtensions().getByType(JavaPluginExtension.class)
                .getSourceSets().getByName(SourceSet.TEST_SOURCE_SET_NAME);

        project.getConfigurations().named(test.getCompileOnlyConfigurationName(), configuration ->
                configuration.getDependencies().addAllLater(project.provider(() -> List.of(
                        extension.getJunitAnnotations().get(),
                        extension.getJunitEmul().get(),
                        extension.getGwttestcaseEmul().get()).stream()
                        .map(notation -> project.getDependencies().create(notation))
                        .toList())));
        // junit-runtime is part of the tests' graph, as the Maven fixtures declare it: the WASM backend transpiles
        // it from its sources jar with the tests. (The Closure backend takes its JavaScript from its JS zip.)
        project.getConfigurations().named(test.getRuntimeOnlyConfigurationName(), configuration ->
                configuration.getDependencies().addLater(extension.getJunitRuntime()
                        .map(notation -> project.getDependencies().create(notation))));

        TaskProvider<J2clModuleTask> testModule = J2clLibraryPlugin.registerModuleTask(project, test,
                TEST_MODULE_TASK, "j2clTestCompileOnlyClasspath", "test");
        NamedDomainObjectProvider<ResolvableConfiguration> testClasspath = j2clClasspath(project, TEST_CLASSPATH,
                "The test runtime classpath that J2CL transpiles.",
                test.getImplementationConfigurationName(), test.getRuntimeOnlyConfigurationName());

        Provider<List<String>> extraClasspath = project.provider(() -> List.of(
                jre.get(),
                extension.getJsinteropAnnotations().get(),
                extension.getInternalAnnotations().get(),
                extension.getJsinteropBase().get(),
                extension.getJspecify().get(),
                extension.getJunitProcessor().get(),
                extension.getJunitRuntime().get(),
                extension.getJunitAnnotations().get(),
                extension.getJunitEmul().get(),
                extension.getGwttestcaseEmul().get()));
        // The order of the Maven plugin's test goal.
        Provider<List<String>> jsZips = project.provider(() -> wasm.get()
                ? List.of(extension.getBootstrapJsZip().get(), extension.getClosureTestJsZip().get(),
                extension.getJreWasmJsZip().get(), extension.getJreJsZip().get(),
                extension.getJunitRuntimeJsZip().get())
                : List.of(extension.getClosureTestJsZip().get(), extension.getBootstrapJsZip().get(),
                extension.getJreJsZip().get(), extension.getJunitRuntimeJsZip().get()));
        Provider<List<String>> junitProcessor = extension.getJunitProcessor().map(List::of);
        Provider<List<String>> processorClasspath = project.provider(() -> List.of(
                extension.getJunitEmul().get(), extension.getGwttestcaseEmul().get()));
        Provider<List<String>> emulSources = project.provider(() -> List.of(
                extension.getJunitEmul().get() + ":sources", extension.getGwttestcaseEmul().get() + ":sources"));

        NamedDomainObjectProvider<ResolvableConfiguration> extraClasspathFiles =
                toolchain(project, "j2clTestExtraClasspath", extraClasspath);
        NamedDomainObjectProvider<ResolvableConfiguration> jsZipFiles = toolchain(project, "j2clTestJsZips", jsZips);
        NamedDomainObjectProvider<ResolvableConfiguration> junitProcessorFiles =
                toolchain(project, "j2clJunitProcessor", junitProcessor);
        NamedDomainObjectProvider<ResolvableConfiguration> processorClasspathFiles =
                toolchain(project, "j2clTestProcessorClasspath", processorClasspath);
        NamedDomainObjectProvider<ResolvableConfiguration> emulSourcesFiles =
                toolchain(project, "j2clTestEmulSources", emulSources);

        TaskProvider<J2clModuleTask> mainModule = project.getTasks()
                .named(J2clLibraryPlugin.MODULE_TASK, J2clModuleTask.class);

        // The tests' graph, toolchain and settings: j2clTest and the variants' tests.
        Action<J2clTestTask> tests = task -> {
            task.setGroup(LifecycleBasePlugin.VERIFICATION_GROUP);
            task.getModuleDescriptor().set(testModule.flatMap(J2clModuleTask::getDescriptor));
            task.getMainModuleDescriptor().set(mainModule.flatMap(J2clModuleTask::getDescriptor));
            task.getRootComponent().set(testClasspath.get().getIncoming().getResolutionResult().getRootComponent());
            task.getMainRootComponent().set(classpath.get().getIncoming().getResolutionResult().getRootComponent());
            addGraph(project, task, classpath.get(), wasm);
            addGraph(project, task, testClasspath.get(), wasm);

            task.getExtraClasspath().from(extraClasspathFiles);
            task.getBootstrapClasspath().from(bootstrapFiles);
            task.getJsZips().from(jsZipFiles);
            task.getWasmJreJsZip().from(wasmJreJsZipFiles);
            task.getJunitProcessor().from(junitProcessorFiles);
            task.getProcessorClasspath().from(processorClasspathFiles);
            task.getEmulSources().set(emulSourcesFiles.get().getIncoming().getArtifacts().getResolvedArtifacts()
                    .map(set -> set.stream().map(ArtifactRef::of).toList()));
            task.getEmulSourcesFiles().from(emulSourcesFiles);

            configureSettings(project, task, extension);
            task.getCompilationLevel().set(options.getCompilationLevel());
            task.getLanguageOut().set(options.getLanguageOut());
            task.getCheckAssertions().set(options.getCheckAssertions());
            task.getInitialScriptFilename().set(options.getInitialScriptFilename());
            task.getWebappDirectory().set(options.getWebappDirectory());
            task.getWebdriver().set(options.getWebdriver());
            task.getTestTimeout().set(options.getTimeout());
            task.getSkipTests().set(options.getSkipTests());
            // Not the application's cache: the tests' classpath and processors differ, so no stage is the same.
            task.getCacheDirectory().set(project.getLayout().getBuildDirectory().dir(TEST_CACHE_DIRECTORY));
        };

        TaskProvider<J2clTestTask> j2clTest = project.getTasks().register(TEST_TASK, J2clTestTask.class, task -> {
            tests.execute(task);
            task.setDescription("Compiles the tests with J2CL and runs them in a browser.");
            task.getReportsDirectory().set(project.getLayout().getBuildDirectory().dir("test-results/" + TEST_TASK));
        });

        project.getTasks().named(LifecycleBasePlugin.CHECK_TASK_NAME, check -> check.dependsOn(j2clTest));

        // Each variant's tests: j2clTest with the variant's defines and translations; check runs them if asked.
        extension.getVariants().all(variant -> {
            String name = variant.getName();
            String taskName = TEST_TASK + capitalize(name);
            TaskProvider<J2clTestTask> variantTest = project.getTasks().register(taskName, J2clTestTask.class,
                    task -> {
                        tests.execute(task);
                        task.setDescription("Runs the J2CL tests with the '" + name + "' variant's settings.");
                        task.getDefines().putAll(variant.getDefines());
                        task.getTranslationsFile().set(variant.getTranslationsFile()
                                .orElse(extension.getTranslationsFile()));
                        task.getTranslationsAuto().set(variant.getTranslationsAuto()
                                .orElse(extension.getTranslationsAuto()));
                        task.getCheckAssertions().set(variant.getCheckAssertions().orElse(options.getCheckAssertions()));
                        task.getRewritePolyfills().set(variant.getRewritePolyfills()
                                .orElse(extension.getRewritePolyfills()));
                        task.getEnv().set(variant.getEnv().orElse(extension.getEnv()));
                        task.getWebappDirectory().set(project.getLayout().getBuildDirectory()
                                .dir("j2cl/test-" + name));
                        task.getReportsDirectory().set(project.getLayout().getBuildDirectory()
                                .dir("test-results/" + taskName));
                        task.getConfigurationCacheDirectory().set(project.getLayout().getBuildDirectory()
                                .dir(VARIANTS_TEST_CACHE_DIRECTORY + "/" + name));
                    });
            project.getTasks().named(LifecycleBasePlugin.CHECK_TASK_NAME, check -> check.dependsOn(
                    variant.getTests().map(enabled -> enabled ? List.of(variantTest) : List.of())));
        });
        // The test sources are J2CL tests, compiled against emulated JUnit: they run in a browser, not on a JVM,
        // and Gradle's test task would fail for lack of a test framework. Projects with JVM tests as well can
        // restore it with tasks.named('test') { setOnlyIf { true } }.
        project.getTasks().named(JavaPlugin.TEST_TASK_NAME, jvmTest -> jvmTest.onlyIf(
                "the test sources are J2CL tests, run by " + TEST_TASK, spec -> false));
    }

    /** A resolvable runtime classpath for J2CL, extending {@code extendsFrom}, with the default replacements. */
    private static NamedDomainObjectProvider<ResolvableConfiguration> j2clClasspath(Project project, String name,
                                                                                    String description,
                                                                                    String... extendsFrom) {
        ObjectFactory objects = project.getObjects();
        return project.getConfigurations().resolvable(name, configuration -> {
            configuration.setDescription(description);
            for (String parent : extendsFrom) {
                configuration.extendsFrom(project.getConfigurations().getByName(parent));
            }
            configuration.attributes(attributes -> javaRuntime(attributes, objects));
            for (String exclusion : DEFAULT_EXCLUSIONS) {
                String[] parts = exclusion.split(":");
                configuration.exclude(Map.of("group", parts[0], "module", parts[1]));
            }
            configuration.getResolutionStrategy().dependencySubstitution(substitutions ->
                    DEFAULT_SUBSTITUTIONS.forEach((from, to) -> substitutions
                            .substitute(substitutions.module(from))
                            .using(substitutions.module(to))
                            .because("J2CL needs a J2CL-compatible replacement")));
        });
    }

    /** Adds the jars, project descriptors and (for WASM) sources jars of {@code resolved}'s graph to the task. */
    private static void addGraph(Project project, J2clCompileTask task, Configuration resolved,
                                 Provider<Boolean> wasm) {
        ObjectFactory objects = project.getObjects();
        ArtifactCollection jars = resolved.getIncoming().artifactView(view -> view
                .componentFilter(id -> id instanceof ModuleComponentIdentifier)).getArtifacts();
        task.getJars().addAll(jars.getResolvedArtifacts().map(set -> set.stream().map(ArtifactRef::of).toList()));
        task.getJarFiles().from(jars.getArtifactFiles());

        ArtifactCollection descriptors = resolved.getIncoming().artifactView(view -> {
            view.withVariantReselection();
            view.lenient(true);
            view.componentFilter(id -> id instanceof ProjectComponentIdentifier);
            // Category too: reselection would otherwise accept the java plugin's mainSourceElements variant,
            // which has no usage but is a "verification" one.
            view.attributes(attributes -> {
                attributes.attribute(Usage.USAGE_ATTRIBUTE,
                        objects.named(Usage.class, J2clLibraryPlugin.J2CL_MODULE_USAGE));
                attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY));
            });
        }).getArtifacts();
        task.getProjectDescriptors().addAll(descriptors.getResolvedArtifacts()
                .map(set -> set.stream().map(ArtifactRef::of).toList()));
        task.getProjectDescriptorFiles().from(descriptors.getArtifactFiles());

        // The WASM backend reads sources jars of jars without .java files. Missing ones are fine.
        ArtifactCollection sources = resolved.getIncoming().artifactView(view -> {
            view.withVariantReselection();
            view.lenient(true);
            view.componentFilter(id -> id instanceof ModuleComponentIdentifier);
            view.attributes(attributes -> {
                attributes.attribute(Category.CATEGORY_ATTRIBUTE,
                        objects.named(Category.class, Category.DOCUMENTATION));
                attributes.attribute(DocsType.DOCS_TYPE_ATTRIBUTE, objects.named(DocsType.class, DocsType.SOURCES));
            });
        }).getArtifacts();
        task.getSourcesJars().addAll(wasm.flatMap(isWasm -> isWasm
                ? sources.getResolvedArtifacts().map(set -> set.stream().map(ArtifactRef::of).toList())
                : project.provider(List::<ArtifactRef>of)));
        task.getSourcesJarFiles().from(wasm.map(isWasm -> isWasm ? sources.getArtifactFiles() : List.of()));
    }

    /**
     * A variant's settings over the extension's. It shares j2clCompile's stage cache for the stages that don't depend
     * on its settings (transpiling the modules that don't run annotation processors) and keeps the others in a
     * directory of its own.
     */
    private static void configureVariant(Project project, J2clCompileTask task, J2clExtension extension,
                                         J2clVariant variant) {
        String name = variant.getName();
        task.getCompilationLevel().set(variant.getCompilationLevel().orElse(extension.getCompilationLevel()));
        task.getInitialScriptFilename().set(variant.getInitialScriptFilename()
                .orElse(extension.getInitialScriptFilename()));
        task.getWebappDirectory().set(variant.getWebappDirectory()
                .orElse(project.getLayout().getBuildDirectory().dir("j2cl/webapp-" + name)));
        task.getDefines().putAll(variant.getDefines());
        task.getTranslationsFile().set(variant.getTranslationsFile().orElse(extension.getTranslationsFile()));
        task.getTranslationsAuto().set(variant.getTranslationsAuto().orElse(extension.getTranslationsAuto()));
        task.getEnableSourcemaps().set(variant.getEnableSourcemaps().orElse(extension.getEnableSourcemaps()));
        task.getLanguageOut().set(variant.getLanguageOut().orElse(extension.getLanguageOut()));
        task.getCheckAssertions().set(variant.getCheckAssertions().orElse(extension.getCheckAssertions()));
        task.getRewritePolyfills().set(variant.getRewritePolyfills().orElse(extension.getRewritePolyfills()));
        task.getEnv().set(variant.getEnv().orElse(extension.getEnv()));
        task.getCacheDirectory().set(project.getLayout().getBuildDirectory().dir(BuildContext.CACHE_DIRECTORY));
        task.getConfigurationCacheDirectory().set(project.getLayout().getBuildDirectory()
                .dir(VARIANTS_CACHE_DIRECTORY + "/" + name));
    }

    /**
     * The XTB files the task's translation settings make XtbResolver look for: every one in the project directory
     * (where it looks) when {@code translationsAuto} is on, or when {@code goog.LOCALE} is defined without a
     * translations file. Read from the task's own properties, so later changes (variants, j2clTest) count.
     */
    private static void trackXtbFiles(Project project, J2clCompileTask task) {
        ConfigurableFileTree all = project.fileTree(project.getLayout().getProjectDirectory(), tree -> {
            tree.include("**/*.xtb");
            tree.exclude("build/**", ".gradle/**");
        });
        RegularFileProperty file = task.getTranslationsFile();
        MapProperty<String, String> defines = task.getDefines();
        task.getXtbFiles().from(task.getTranslationsAuto().map(auto ->
                auto || (!file.isPresent() && defines.get().containsKey("goog.LOCALE")) ? all : List.of()));
    }

    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /** The extension's settings; j2clTest then overrides the ones its test block sets. */
    private static void configureSettings(Project project, J2clCompileTask task, J2clExtension extension) {
        task.getCompilationLevel().set(extension.getCompilationLevel());
        task.getBackend().set(extension.getBackend());
        task.getInitialScriptFilename().set(extension.getInitialScriptFilename());
        task.getDefines().set(extension.getDefines());
        task.getRewritePolyfills().set(extension.getRewritePolyfills());
        task.getTranslationsAuto().set(extension.getTranslationsAuto());
        task.getTranslationsFile().set(extension.getTranslationsFile());
        trackXtbFiles(project, task);
        task.getEnableSourcemaps().set(extension.getEnableSourcemaps());
        task.getLanguageOut().set(extension.getLanguageOut());
        task.getCheckAssertions().set(extension.getCheckAssertions());
        task.getEnv().set(extension.getEnv());
        task.getAnnotationProcessorsArgs().set(extension.getAnnotationProcessorsArgs());
        task.getWasmEntryPoints().set(extension.getWasmEntryPoints());

        task.getWebappDirectory().set(extension.getWebappDirectory());
        task.getProjectDirectory().set(project.getLayout().getProjectDirectory());
        task.getSharedCacheDir().set(extension.getSharedCacheDir());
        task.getSharedCacheVerify().set(extension.getSharedCacheVerify());
        task.getSharedCacheMaxAgeDays().set(extension.getSharedCacheMaxAgeDays());
        task.getWorkerMaxHeapSize().set(extension.getWorkerMaxHeapSize());

        task.getWasmOpt().set(extension.getWasmOpt());
        task.getBinaryenVersion().set(extension.getBinaryenVersion());
        task.getBinaryenDownloadUrl().set(extension.getBinaryenDownloadUrl());
        task.getBinaryenInstallDirectory().set(new java.io.File(project.getGradle().getGradleUserHomeDir(),
                BINARYEN_DIRECTORY));
        task.getOffline().set(project.getGradle().getStartParameter().isOffline());
    }

    private static void setConventions(Project project, J2clExtension extension) {
        String name = project.getName();
        extension.getCompilationLevel().convention("ADVANCED_OPTIMIZATIONS");
        extension.getBackend().convention("CLOSURE");
        extension.getInitialScriptFilename().convention(name + "/" + name + ".js");
        extension.getWebappDirectory().convention(project.getLayout().getBuildDirectory().dir("j2cl/webapp"));
        extension.getRewritePolyfills().convention(false);
        extension.getTranslationsAuto().convention(false);
        extension.getEnableSourcemaps().convention(false);
        extension.getLanguageOut().convention("ECMASCRIPT_2017");
        extension.getCheckAssertions().convention(false);
        extension.getEnv().convention("BROWSER");
        extension.getSharedCacheVerify().convention(false);
        extension.getSharedCacheMaxAgeDays().convention(30);
        extension.getBinaryenVersion().convention(BinaryenInstaller.DEFAULT_VERSION);
        extension.getBinaryenDownloadUrl().convention(BinaryenInstaller.DEFAULT_DOWNLOAD_URL);

        extension.getWatch().getEnableSourcemaps().convention(true);

        J2clTestOptions test = extension.getTest();
        test.getCompilationLevel().convention("SIMPLE_OPTIMIZATIONS");
        test.getLanguageOut().convention("ECMASCRIPT5");
        test.getCheckAssertions().convention(true);
        test.getWebdriver().convention("htmlunit");
        test.getTimeout().convention(60);
        test.getSkipTests().convention(project.getProviders().gradleProperty("j2cl.skipTests")
                .map(value -> value.isEmpty() || Boolean.parseBoolean(value)).orElse(false));
        test.getWebappDirectory().convention(project.getLayout().getBuildDirectory().dir("j2cl/test"));
        test.getInitialScriptFilename().convention(name + "/test.js");

        Provider<String> version = extension.getJ2clVersion().convention(Versions.J2CL_VERSION);
        String j2cl = "org.treblereel.j2cl:";
        extension.getJre().convention(version.map(v -> j2cl + "jre:" + v));
        extension.getJreWasm().convention(version.map(v -> j2cl + "jre-j2wasm:" + v));
        extension.getBootstrapClasspath().convention(version.map(v -> j2cl + "javac-bootstrap-classpath:" + v));
        extension.getBootstrapClasspathWasm().convention(version.map(v -> j2cl + "javac-bootstrap-classpath-wasm:" + v));
        extension.getJreJsZip().convention(version.map(v -> j2cl + "jre:" + v + ":jszip@zip"));
        extension.getJreWasmJsZip().convention(version.map(v -> j2cl + "jre-j2wasm:" + v + ":jszip@zip"));
        extension.getBootstrapJsZip().convention(version.map(v -> j2cl + "bootstrap:" + v + ":jszip@zip"));
        extension.getInternalAnnotations().convention(version.map(v -> j2cl + "gwt-internal-annotations:" + v));
        extension.getJspecify().convention("org.jspecify:jspecify:1.0.0");
        extension.getJsinteropAnnotations().convention("com.google.jsinterop:jsinterop-annotations:2.1.0");
        extension.getJsinteropBase().convention("org.kie.j2cl.tools.jsinterop:jsinterop-base:1.1.1");
        extension.getJunitProcessor().convention(version.map(v -> j2cl + "junit-processor:" + v));
        extension.getJunitRuntime().convention(version.map(v -> j2cl + "junit-runtime:" + v));
        extension.getJunitRuntimeJsZip().convention(version.map(v -> j2cl + "junit-runtime:" + v + ":jszip@zip"));
        extension.getJunitAnnotations().convention(version.map(v -> j2cl + "junit-annotations:" + v));
        extension.getJunitEmul().convention(version.map(v -> j2cl + "junit-emul:" + v));
        extension.getGwttestcaseEmul().convention(version.map(v -> j2cl + "gwttestcase-emul:" + v));
        extension.getClosureTestJsZip().convention(version.map(v -> j2cl + "closure-test:" + v + ":jszip@zip"));
    }

    /** A bucket {@code name} holding the given single artifacts, and the resolvable {@code nameFiles}. */
    private static NamedDomainObjectProvider<ResolvableConfiguration> toolchain(Project project, String name,
                                                                                Provider<List<String>> notations) {
        NamedDomainObjectProvider<DependencyScopeConfiguration> bucket = project.getConfigurations()
                .dependencyScope(name, configuration -> configuration.getDependencies().addAllLater(
                        notations.map(list -> list.stream()
                                .map(notation -> project.getDependencies().create(notation))
                                .toList())));
        return project.getConfigurations().resolvable(name + "Files", configuration -> {
            configuration.extendsFrom(bucket.get());
            configuration.setTransitive(false);
            configuration.attributes(attributes -> javaRuntime(attributes, project.getObjects()));
        });
    }

    static void javaRuntime(AttributeContainer attributes, ObjectFactory objects) {
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, Usage.JAVA_RUNTIME));
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY));
        attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                objects.named(LibraryElements.class, LibraryElements.JAR));
        attributes.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.class, Bundling.EXTERNAL));
        attributes.attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment.class, TargetJvmEnvironment.STANDARD_JVM));
    }
}
