package org.treblereel.j2cl.gradle;

import org.gradle.api.provider.Property;

/**
 * The {@code j2cl { watch { } }} block: settings of {@code j2clWatch}, which is {@code j2clCompile} for development,
 * meant to run as {@code ./gradlew j2clWatch --continuous}. They match the Maven plugin's {@code watch} goal.
 */
public abstract class J2clWatchOptions {

    /** Unset (the default), {@code j2cl.compilationLevel}. {@code BUNDLE_JAR} recompiles fastest. */
    public abstract Property<String> getCompilationLevel();

    /** Default true. */
    public abstract Property<Boolean> getEnableSourcemaps();
}
