package org.treblereel.j2cl.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;

/**
 * The {@code j2cl { test { } }} block: settings of {@code j2clTest} that differ from the application build. Each
 * matches a parameter of the Maven plugin's {@code test} goal and has the same default, except
 * {@link #getWebappDirectory()}, which defaults to {@code build/j2cl/test}. The other settings of {@code j2cl { }}
 * (defines, backend, processor arguments, ...) apply to the tests too.
 */
public abstract class J2clTestOptions {

    /** Default {@code SIMPLE_OPTIMIZATIONS}. */
    public abstract Property<String> getCompilationLevel();

    /** Default {@code ECMASCRIPT5}. */
    public abstract Property<String> getLanguageOut();

    /** Keep J2CL's assertion checks in the tests. Default true. */
    public abstract Property<Boolean> getCheckAssertions();

    /** {@code htmlunit} (default) or {@code chrome}, which needs Chrome installed. */
    public abstract Property<String> getWebdriver();

    /** Seconds each test class may run. Default 60. */
    public abstract Property<Integer> getTimeout();

    /**
     * Compile the tests and their pages without running them, like Maven's {@code skipTests}. Default false, or the
     * Gradle property {@code j2cl.skipTests} ({@code -Pj2cl.skipTests}). To skip them entirely: {@code -x j2clTest}.
     */
    public abstract Property<Boolean> getSkipTests();

    /** Where the compiled tests and their HTML pages go. Default {@code build/j2cl/test}. */
    public abstract DirectoryProperty getWebappDirectory();

    /** The tests' script name, relative to {@link #getWebappDirectory()}. Default {@code <name>/test.js}. */
    public abstract Property<String> getInitialScriptFilename();
}
