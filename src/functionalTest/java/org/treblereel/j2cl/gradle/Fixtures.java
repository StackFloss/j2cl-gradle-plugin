package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;

/** Copies a fixture from {@code src/functionalTest/resources/fixtures} and runs Gradle on it. */
final class Fixtures {
    private Fixtures() {
    }

    static Path copy(String name, Path target) {
        try {
            URL url = Objects.requireNonNull(Fixtures.class.getResource("/fixtures/" + name), "No fixture " + name);
            Path source = Path.of(url.toURI());
            try (Stream<Path> files = Files.walk(source)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    Path destination = target.resolve(source.relativize(file).toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(destination);
                    } else {
                        Files.copy(file, destination);
                    }
                }
            }
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static GradleRunner runner(Path projectDir, String... arguments) {
        List<String> args = new ArrayList<>(List.of(arguments));
        args.add("--configuration-cache");
        args.add("--stacktrace");
        // A deprecation in the plugin fails the test instead of passing unnoticed.
        args.add("--warning-mode=fail");
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(args)
                .forwardOutput();
    }

    static BuildResult build(Path projectDir, String... arguments) {
        return runner(projectDir, arguments).build();
    }
}
