package org.treblereel.j2cl.gradle;

import org.gradle.api.Named;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/**
 * One more compilation of the application, from {@code j2cl { variants { <name> { } } }}: the Gradle form of a further
 * Maven {@code build} execution, typically one per locale. It gets the task {@code j2clCompile<Name>}, run by
 * {@code assemble}.
 *
 * <p>Unset properties take the value of {@code j2cl { }}; {@link #getDefines()} are added to its defines. The
 * project's dependencies, backend and toolchain are the application's.
 */
public abstract class J2clVariant implements Named {

    /** The variant's name, from {@code variants { <name> { } }}. */
    @Override
    public abstract String getName();

    public abstract Property<String> getCompilationLevel();

    public abstract Property<String> getInitialScriptFilename();

    /**
     * Default {@code build/j2cl/webapp-<name>}. Each compilation needs a directory of its own: Gradle can't tell
     * apart the files of tasks that share an output directory.
     */
    public abstract DirectoryProperty getWebappDirectory();

    /** Added to {@code j2cl.defines}, replacing the ones with the same name, e.g. {@code goog.LOCALE}. */
    public abstract MapProperty<String, String> getDefines();

    public abstract RegularFileProperty getTranslationsFile();

    public abstract Property<Boolean> getTranslationsAuto();

    public abstract Property<Boolean> getEnableSourcemaps();

    public abstract Property<String> getLanguageOut();

    public abstract Property<Boolean> getCheckAssertions();

    public abstract Property<Boolean> getRewritePolyfills();

    public abstract Property<String> getEnv();

    /**
     * Whether {@code check} also runs the tests with this variant's settings, as the task {@code j2clTest<Name>}.
     * They take the variant's defines, translations, {@code checkAssertions}, {@code rewritePolyfills} and
     * {@code env}; the rest comes from {@code j2cl { test { } }}. Default false: {@code j2clTest<Name>} then only runs
     * when asked for.
     */
    public abstract Property<Boolean> getTests();
}
