package org.treblereel.j2cl.gradle;

import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/**
 * The {@code j2cl { }} extension. Each property matches a parameter of the Maven plugin's {@code build} goal and has
 * the same default, except {@link #getWebappDirectory()}, which defaults to {@code build/j2cl/webapp}.
 */
public abstract class J2clExtension {

    /** {@code ADVANCED_OPTIMIZATIONS} (default), {@code SIMPLE_OPTIMIZATIONS}, {@code WHITESPACE_ONLY} or {@code BUNDLE_JAR}. */
    public abstract Property<String> getCompilationLevel();

    /** {@code CLOSURE} (default) or {@code WASM}. */
    public abstract Property<String> getBackend();

    /** The output script, relative to {@link #getWebappDirectory()}. Default {@code <name>/<name>.js}. */
    public abstract Property<String> getInitialScriptFilename();

    public abstract DirectoryProperty getWebappDirectory();

    /** Closure {@code @define} overrides; also passed to annotation processors as options. */
    public abstract MapProperty<String, String> getDefines();

    public abstract Property<Boolean> getRewritePolyfills();

    /** Look for XTB files by {@code goog.LOCALE} instead of using {@link #getTranslationsFile()}. */
    public abstract Property<Boolean> getTranslationsAuto();

    /** The XTB file with translated messages. */
    public abstract RegularFileProperty getTranslationsFile();

    public abstract Property<Boolean> getEnableSourcemaps();

    /** Closure's {@code language_out}. Default {@code ECMASCRIPT_2017}. */
    public abstract Property<String> getLanguageOut();

    /** Keep J2CL's assertion checks in the output. Default false. */
    public abstract Property<Boolean> getCheckAssertions();

    /** Closure's {@code env}. Default {@code BROWSER}. */
    public abstract Property<String> getEnv();

    /** Annotation processor options. They override matching {@link #getDefines() defines}. */
    public abstract MapProperty<String, String> getAnnotationProcessorsArgs();

    /** WASM entry points, {@code qualified.ClassName#methodName}; both parts accept {@code .*}. */
    public abstract ListProperty<String> getWasmEntryPoints();

    /**
     * A directory shared with other builds for the stages of jar dependencies whose own dependencies are all jars.
     * Unset (the default), every stage stays in this project's build directory.
     */
    public abstract DirectoryProperty getSharedCacheDir();

    /** Check every file of a shared cache entry against its manifest on each use. Default false. */
    public abstract Property<Boolean> getSharedCacheVerify();

    /** Shared cache entries unused for this many days are deleted. Default 30. */
    public abstract Property<Integer> getSharedCacheMaxAgeDays();

    /** Maximum heap of the J2CL worker process, e.g. {@code 2g}. Unset, the JVM default. */
    public abstract Property<String> getWorkerMaxHeapSize();

    // --- Binaryen (WASM backend) -------------------------------------------------------------------------------

    /**
     * An installed {@code wasm-opt}. Unset (the default), the plugin downloads Binaryen {@link #getBinaryenVersion()}
     * into the Gradle user home the first time a WASM build needs it.
     */
    public abstract RegularFileProperty getWasmOpt();

    /** The Binaryen release to download, e.g. {@code 125} for {@code version_125}. Default {@code 125}. */
    public abstract Property<String> getBinaryenVersion();

    /** Where Binaryen's releases are downloaded from: GitHub, or a mirror with the same layout. */
    public abstract Property<String> getBinaryenDownloadUrl();

    /**
     * Further compilations of the application with other settings, e.g. one per locale. Each gets the task
     * {@code j2clCompile<Name>}; see {@link J2clVariant}.
     */
    public abstract NamedDomainObjectContainer<J2clVariant> getVariants();

    public void variants(Action<? super NamedDomainObjectContainer<J2clVariant>> action) {
        action.execute(getVariants());
    }

    /** Settings of {@code j2clTest}. */
    @Nested
    public abstract J2clTestOptions getTest();

    public void test(Action<? super J2clTestOptions> action) {
        action.execute(getTest());
    }

    /** Settings of {@code j2clWatch}. */
    @Nested
    public abstract J2clWatchOptions getWatch();

    public void watch(Action<? super J2clWatchOptions> action) {
        action.execute(getWatch());
    }

    // --- Toolchain ---------------------------------------------------------------------------------------------

    /** The J2CL version the toolchain coordinates below default to. */
    public abstract Property<String> getJ2clVersion();

    public abstract Property<String> getJre();

    public abstract Property<String> getJreWasm();

    public abstract Property<String> getBootstrapClasspath();

    public abstract Property<String> getBootstrapClasspathWasm();

    public abstract Property<String> getJreJsZip();

    public abstract Property<String> getJreWasmJsZip();

    public abstract Property<String> getBootstrapJsZip();

    public abstract Property<String> getJspecify();

    public abstract Property<String> getInternalAnnotations();

    public abstract Property<String> getJsinteropAnnotations();

    public abstract Property<String> getJsinteropBase();

    // --- Test toolchain ----------------------------------------------------------------------------------------

    /** The annotation processor that generates the test suites of {@code @J2clTestInput} classes. */
    public abstract Property<String> getJunitProcessor();

    public abstract Property<String> getJunitRuntime();

    public abstract Property<String> getJunitRuntimeJsZip();

    /** Added to {@code testCompileOnly}, so the tests compile with javac too. */
    public abstract Property<String> getJunitAnnotations();

    /** Added to {@code testCompileOnly}; its sources are transpiled with the tests. */
    public abstract Property<String> getJunitEmul();

    /** Added to {@code testCompileOnly}; its sources are transpiled with the tests. */
    public abstract Property<String> getGwttestcaseEmul();

    public abstract Property<String> getClosureTestJsZip();
}
