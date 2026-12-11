package org.treblereel.j2cl.plugin.context;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.treblereel.j2cl.plugin.config.Config;
import org.treblereel.j2cl.plugin.config.ConfigurationFingerprint;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.model.JarDependency;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.tools.AptPath;
import org.treblereel.j2cl.plugin.tools.ProcessorOptions;
import org.treblereel.j2cl.plugin.tools.ServiceFileReader;
import org.treblereel.j2cl.plugin.task.OutputTypes;

public class BuildContext implements AutoCloseable {

  /** The cache's directory name under the build directory, by convention. */
  public final static String CACHE_DIRECTORY = "j2cl-plugin-cache";

  private final Config config;
  private final Path projectBaseDir;
  private final Path outputDirectory;

  private final AtomicBoolean failed = new AtomicBoolean(false);
  private final Map<OutputTypes, String> configurationHashes = new ConcurrentHashMap<>();

  public String configurationHash(OutputTypes type) {
    return configurationHashes.computeIfAbsent(type, key -> {
      String hash = ConfigurationFingerprint.hash(config, key, compilerConfiguration());
      if (translations.isEmpty() || !ConfigurationFingerprint.isClosureStage(key)) {
        return hash;
      }
      return com.google.common.hash.Hashing.sha256().hashString(hash + '\n' + translations,
              java.nio.charset.StandardCharsets.UTF_8).toString();
    });
  }

  private String translations = "";

  /**
   * The XTB files the build translates with. Their contents count toward the Closure stages only: the Java stages
   * don't read them, so builds with other translations (another locale) share those.
   */
  public void setTranslationFiles(List<Path> files) {
    translations = files.isEmpty() ? "" : files.stream().map(path -> path.toAbsolutePath().normalize().toString())
            .toList() + org.treblereel.j2cl.plugin.tools.Hashing.hash(files);
    configurationHashes.clear();
  }

  /**
   * The configuration hash of a dependency's stage: {@link #configurationHash} and, from the bytecode on, the
   * processor arguments (which include the defines) that the annotation processors of the dependency and of its
   * dependencies declare they read.
   */
  public String stageConfigurationHash(Dependency dependency, OutputTypes type) {
    String configuration = configurationHash(type);
    if (!usesProcessorArguments(dependency, type)) {
      return configuration;
    }
    return com.google.common.hash.Hashing.sha256().hashString(configuration + '\n'
            + ConfigurationFingerprint.processorArguments(processorArguments(dependency)),
            java.nio.charset.StandardCharsets.UTF_8).toString();
  }

  /**
   * Whether a dependency's stage depends on processor arguments: from the bytecode on, if the processors of the
   * dependency or of its dependencies declare an option that this build sets.
   */
  public boolean usesProcessorArguments(Dependency dependency, OutputTypes type) {
    if (type == OutputTypes.UNZIPPED_DEPENDENCIES || type == OutputTypes.STRIPPED_SOURCES) {
      return false;
    }
    return !processorArguments(dependency).isEmpty();
  }

  /** The processor arguments a dependency's output depends on. */
  private Map<String, String> processorArguments(Dependency dependency) {
    return processorOptions(dependency).select(config.annotationProcessorsArgs());
  }

  /**
   * Whether a dependency's stage depends on the defines, through annotation processors that read them: other
   * variants of the build (another locale, say) can't share it.
   */
  private boolean usesDefines(Dependency dependency, OutputTypes type) {
    if (type == OutputTypes.UNZIPPED_DEPENDENCIES || type == OutputTypes.STRIPPED_SOURCES) {
      return false;
    }
    return processorOptions(dependency).readsAny(config.defines().keySet());
  }

  private final Map<String, ProcessorOptions> processors = new java.util.HashMap<>();

  /** The options the processors of a dependency and of its dependencies read. */
  synchronized ProcessorOptions processorOptions(Dependency dependency) {
    ProcessorOptions known = processors.get(dependency.key());
    if (known != null) {
      return known;
    }
    processors.put(dependency.key(), ProcessorOptions.NONE); // a cycle contributes nothing
    ProcessorOptions result = ownProcessorOptions(dependency);
    for (Dependency child : dependency.getDependencies()) {
      result = result.plus(processorOptions(child));
    }
    processors.put(dependency.key(), result);
    return result;
  }

  /**
   * The options of the processors ByteCodeTask runs for a module: its processor path, processors on its compile-only
   * path, and the build's extra processors.
   */
  private ProcessorOptions ownProcessorOptions(Dependency dependency) {
    List<String> names = new ArrayList<>();
    List<File> processorPath = new ArrayList<>();
    List<File> classpath = new ArrayList<>();
    for (AptPath extra : config.getExtraAnnotationProcessors()) {
      names.addAll(extra.annotationProcessorName());
      processorPath.add(extra.annotationProcessorFile());
    }
    if (dependency instanceof SourceDependency source && !ignoreAnnotationProcessors) {
      for (AptPath aptPath : source.getAnnotationProcessors()) {
        names.addAll(aptPath.annotationProcessorName());
        processorPath.add(aptPath.annotationProcessorFile());
      }
      if (source.getCompileOnlyClasspath().stream().anyMatch(file -> !ServiceFileReader.processorsIn(file).isEmpty())) {
        processorPath.addAll(source.getCompileOnlyClasspath());
      }
      classpath.addAll(source.getCompileClasspath());
    }
    for (Dependency child : dependency.getDependencies()) {
      if (child instanceof JarDependency jar && jar.bytecodeJar() != null) {
        classpath.add(jar.bytecodeJar());
      }
    }
    classpath.addAll(config.getExtraClasspath());
    return ProcessorOptions.of(names, processorPath, classpath);
  }

  private Path configurationDirectory;

  /**
   * Where the stages that depend on this build's own settings go: the Closure stages, and every stage of the
   * dependencies whose annotation processors read a define. The other stages stay in the output directory,
   * which builds with other settings (another locale, say) can then share. Unset, everything goes to the output
   * directory.
   */
  public void setConfigurationDirectory(Path configurationDirectory) {
    this.configurationDirectory = configurationDirectory;
  }

  public Path getConfigurationDirectory() {
    return configurationDirectory;
  }

  /** The cache directory holding a dependency's stage, one subdirectory per dependency. */
  public Path stageRoot(Dependency dependency, OutputTypes type) {
    if (configurationDirectory != null
            && (ConfigurationFingerprint.isClosureStage(type) || usesDefines(dependency, type))) {
      return configurationDirectory;
    }
    return outputDirectory;
  }

  /** Where a dependency's stage writes its output when it isn't in the shared cache. */
  public Path stagePath(Dependency dependency, OutputTypes type) {
    return stageRoot(dependency, type).resolve(dependency.key()).resolve(type.getName());
  }

  private final Map<String, String> jarHashes = new ConcurrentHashMap<>();

  /**
   * A dependency's content hash. A jar's is computed once per version of its file (path, size, modification time):
   * every stage of every dependency that compiles against it asks for it.
   */
  public String dependencyHash(Dependency dependency) {
    if (dependency instanceof JarDependency jar && jar.bytecodeJar() != null) {
      File file = jar.bytecodeJar();
      String version = file.getAbsolutePath() + '\n' + file.length() + '\n' + file.lastModified();
      return jarHashes.computeIfAbsent(version, key -> jar.getHash());
    }
    return dependency.getHash();
  }

  private SharedCache sharedCache;
  private final Map<String, Boolean> shareable = new ConcurrentHashMap<>();

  /** The cache shared with other builds ({@code sharedCacheDir}), or null if this build keeps everything to itself. */
  public SharedCache getSharedCache() {
    return sharedCache;
  }

  public void setSharedCache(SharedCache sharedCache) {
    this.sharedCache = sharedCache;
  }

  /**
   * Whether a dependency's stages go to the shared cache: a jar whose dependencies are all jars, so that its stages
   * read nothing but jars and the build configuration. A dependency on a module of the reactor keeps it local.
   */
  public boolean isShared(Dependency dependency) {
    if (sharedCache == null || !(dependency instanceof JarDependency)) {
      return false;
    }
    return shareable.computeIfAbsent(dependency.key(), key -> onlyJars(dependency, new java.util.HashSet<>()));
  }

  private static boolean onlyJars(Dependency dependency, java.util.Set<String> visited) {
    for (Dependency child : dependency.getDependencies()) {
      if (!(child instanceof JarDependency)) {
        return false;
      }
      if (visited.add(child.key()) && !onlyJars(child, visited)) {
        return false;
      }
    }
    return true;
  }

  private String compilerConfiguration() {
    Map<String, String> settings = new TreeMap<>();
    settings.put("ignoreAnnotationProcessors", Boolean.toString(ignoreAnnotationProcessors));
    settings.put("watchMode", Boolean.toString(watchMode));
    if (!ignoreAnnotationProcessors) {
      settings.put("compiler", compilerSettings);
    }
    return new com.google.gson.Gson().toJson(settings);
  }

  private String compilerSettings = "";

  /**
   * The build tool's compiler settings for every module of the build (javac options, processor arguments, …), in any
   * stable textual form. A change to them invalidates every compiled stage.
   */
  public void setCompilerSettings(String compilerSettings) {
    this.compilerSettings = java.util.Objects.requireNonNull(compilerSettings);
    configurationHashes.clear();
  }

  /**
   * @param projectBaseDir  the project's base directory; relative paths in the configuration resolve against it
   * @param outputDirectory the per-dependency cache, by convention {@code <buildDir>/}{@value #CACHE_DIRECTORY}
   */
  public BuildContext(Path projectBaseDir, Path outputDirectory, Config config) {
    this.projectBaseDir = projectBaseDir;
    this.outputDirectory = outputDirectory;
    this.config = config;
  }

  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  public ExecutorService executor() {
    return executor;
  }

  public Config getConfig() {
    return config;
  }

  public boolean isIgnoreAnnotationProcessors() {
    return ignoreAnnotationProcessors;
  }

  public void setIgnoreAnnotationProcessors(boolean ignore) {
    this.ignoreAnnotationProcessors = ignore;
    configurationHashes.clear();
    synchronized (this) {
      processors.clear();
    }
  }

  public void markFailed() {
    failed.set(true);
  }

  public void resetFailed() {
    failed.set(false);
  }

  public boolean hasFailed() {
    return failed.get();
  }

  @Override
  public void close() {
    executor.shutdown();
  }

  public Path getOutputDirectory() {
    return outputDirectory;
  }

  public java.io.File getProjectBaseDir() {
    return projectBaseDir.toFile();
  }

  private boolean ignoreAnnotationProcessors;
  private boolean watchMode;

  public boolean isWatchMode() {
    return watchMode;
  }

  public void setWatchMode(boolean watchMode) {
    this.watchMode = watchMode;
    configurationHashes.clear();
  }

  private final List<Path> additionalXtbSearchPaths = new ArrayList<>();

  public List<Path> getAdditionalXtbSearchPaths() {
    return additionalXtbSearchPaths;
  }

  public void addXtbSearchPath(Path path) {
    if (!additionalXtbSearchPaths.contains(path)) {
      additionalXtbSearchPaths.add(path);
    }
  }
}
