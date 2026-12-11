package org.treblereel.j2cl.gradle;

import java.nio.file.Path;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.logging.Logging;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;
import org.treblereel.j2cl.gradle.worker.CompileRequest;
import org.treblereel.j2cl.gradle.worker.J2clCompiler;
import org.treblereel.j2cl.gradle.worker.J2clTestRunner;
import org.treblereel.j2cl.gradle.worker.Json;

/** Runs {@link J2clCompiler}, or {@link J2clTestRunner}, in a worker process, apart from Gradle's own classpath. */
public abstract class J2clCompileWorkAction implements WorkAction<J2clCompileWorkAction.Parameters> {

    public interface Parameters extends WorkParameters {
        /** A JSON {@link CompileRequest}. */
        RegularFileProperty getRequest();
    }

    @Override
    public void execute() {
        CompileRequest request = Json.read(getParameters().getRequest().get().getAsFile().toPath(), CompileRequest.class);
        GradleBuildLog log = new GradleBuildLog(Logging.getLogger(J2clCompileWorkAction.class));
        // Tasks that share a stage cache (j2clCompile and its variants, say) take turns: Gradle may run them at
        // the same time, in other worker processes.
        try (CacheLock ignored = CacheLock.acquire(Path.of(request.cacheDir))) {
            if (request.test == null) {
                new J2clCompiler(request, log).compile();
            } else {
                J2clTestRunner.runAndReport(request, log);
            }
        }
    }
}
