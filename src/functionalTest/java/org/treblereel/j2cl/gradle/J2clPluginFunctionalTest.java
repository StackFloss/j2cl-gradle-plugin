package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertTrue;

class J2clPluginFunctionalTest {

    @TempDir
    Path projectDir;

    @Test
    void pluginAppliesJavaPlugin() throws IOException {
        Files.writeString(projectDir.resolve("settings.gradle"), "rootProject.name = 'fixture'\n");
        Files.writeString(projectDir.resolve("build.gradle"), """
                plugins {
                    id 'com.stackfloss.j2cl'
                }
                tasks.register('checkJava') {
                    def applied = project.plugins.hasPlugin('java')
                    doLast { println "java applied: " + applied }
                }
                """);

        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments("checkJava", "--configuration-cache")
                .forwardOutput()
                .build();

        assertTrue(result.getOutput().contains("java applied: true"), result.getOutput());
    }
}
