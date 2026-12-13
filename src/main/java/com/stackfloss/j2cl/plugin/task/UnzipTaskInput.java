package com.stackfloss.j2cl.plugin.task;

import java.io.IOException;

import com.stackfloss.j2cl.plugin.context.BuildContext;
import com.stackfloss.j2cl.plugin.log.BuildLog;
import com.stackfloss.j2cl.plugin.model.Dependency;
import com.stackfloss.j2cl.plugin.model.JarDependency;
import com.stackfloss.j2cl.plugin.model.SourceDependency;
import com.stackfloss.j2cl.plugin.utils.FileUtils;

public class UnzipTaskInput extends TaskInput {

  public UnzipTaskInput(Dependency dep, BuildContext buildContext, BuildLog logger) {
    super(dep, buildContext, logger);
  }

  @Override
  public OutputTypes getOutputTypes() {
    return OutputTypes.UNZIPPED_DEPENDENCIES;
  }

  @Override
  public void process() {
    if (!dependency.isSourceMapped()) {
      FileUtils.extractZip(((JarDependency)dependency).bytecodeJar(), outputPath(), dependency);
    } else {
      ((SourceDependency) dependency).getSourcePaths().forEach(resourcePath -> {
        try {
          FileUtils.copyDirectory(resourcePath, outputPath());
        } catch (IOException e) {
          throw new RuntimeException("Failed to copy resources for dependency " + dependency.key(), e);
        }
      });
    }
  }

}
