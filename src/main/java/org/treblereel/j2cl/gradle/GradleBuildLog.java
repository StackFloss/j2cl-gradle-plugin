package org.treblereel.j2cl.gradle;

import org.gradle.api.logging.Logger;
import org.treblereel.j2cl.plugin.log.BuildLog;

/** Sends the pipeline's log to Gradle. */
public final class GradleBuildLog implements BuildLog {
    private final Logger logger;

    public GradleBuildLog(Logger logger) {
        this.logger = logger;
    }

    @Override
    public void debug(String msg) {
        logger.debug(msg);
    }

    @Override
    public void info(String msg) {
        // The pipeline reports every stage at info; Gradle shows lifecycle by default and info with --info.
        logger.info(msg);
    }

    @Override
    public void warn(String msg) {
        logger.warn(msg);
    }

    @Override
    public void warn(String msg, Throwable t) {
        logger.warn(msg, t);
    }

    @Override
    public void warn(Throwable t) {
        logger.warn(String.valueOf(t.getMessage()), t);
    }

    @Override
    public void error(String msg) {
        logger.error(msg);
    }

    @Override
    public void error(String msg, Throwable t) {
        logger.error(msg, t);
    }

    @Override
    public void error(Throwable t) {
        logger.error(String.valueOf(t.getMessage()), t);
    }
}
