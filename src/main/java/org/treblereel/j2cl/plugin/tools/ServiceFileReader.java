package org.treblereel.j2cl.plugin.tools;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ServiceFileReader {

  private static final String SERVICE_PATH =
          "META-INF/services/javax.annotation.processing.Processor";

  public static List<String> readProcessors(Path jar) throws IOException {
    try (ZipFile zf = new ZipFile(jar.toFile())) {
      ZipEntry e = zf.getEntry(SERVICE_PATH);
      if (e == null) {
        return List.of();
      }
      try (InputStream in = zf.getInputStream(e);
           BufferedReader br = new BufferedReader(
                   new InputStreamReader(in, StandardCharsets.UTF_8))) {

        return br.lines()
                .map(ServiceFileReader::stripBOM)
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !s.startsWith("#"))
                .collect(Collectors.toList());
      }
    }
  }

  /**
   * The annotation processors a jar or a classes/resources directory declares in its service file; empty if it
   * declares none or can't be read.
   */
  public static List<String> processorsIn(java.io.File file) {
    try {
      if (file.isFile()) {
        return readProcessors(file.toPath());
      }
      Path serviceFile = file.toPath().resolve(SERVICE_PATH);
      if (java.nio.file.Files.isRegularFile(serviceFile)) {
        return java.nio.file.Files.readAllLines(serviceFile, StandardCharsets.UTF_8).stream()
                .map(ServiceFileReader::stripBOM)
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !s.startsWith("#"))
                .collect(Collectors.toList());
      }
    } catch (IOException e) {
      // not an annotation processor
    }
    return List.of();
  }

  static String stripBOM(String s) {
    if (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') {
      return s.substring(1);
    }
    return s;
  }
}