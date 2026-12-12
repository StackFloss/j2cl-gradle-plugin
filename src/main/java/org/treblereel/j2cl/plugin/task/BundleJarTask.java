package org.treblereel.j2cl.plugin.task;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.javascript.jscomp.Compiler;
import com.google.javascript.jscomp.CompilerInput;
import com.google.javascript.jscomp.CompilerOptions;
import com.google.javascript.jscomp.SourceFile;
import com.google.javascript.jscomp.deps.ClosureBundler;
import com.google.javascript.jscomp.deps.ModuleLoader;
import com.google.javascript.jscomp.deps.SortedDependencies;
import com.google.javascript.jscomp.parsing.parser.FeatureSet;
import com.google.javascript.jscomp.transpile.BaseTranspiler;
import com.google.javascript.jscomp.transpile.Transpiler;
import org.treblereel.j2cl.plugin.Versions;
import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.tools.ClosureCompiler;
import org.treblereel.j2cl.plugin.utils.FileUtils;

public class BundleJarTask extends TaskInput {

    private static final PathMatcher BUNDLE_JS = withSuffix(ClosureBundleTask.BUNDLE_JS_EXTENSION);

    public BundleJarTask(Dependency dep, BuildContext buildContext, BuildLog buildLog) {
        super(dep, buildContext, buildLog);
    }

    @Override
    public OutputTypes getOutputTypes() {
        return OutputTypes.BUNDLED_JS_APP;
    }

    @Override
    public void process() {
        TaskOutput selfBundled = input(dependency, OutputTypes.BUNDLED_JS);
        List<Dependency> allDeps = getFlattenDependencies();
        // In load order: input keeps the dependencies' order, so each bundle follows those it needs
        TaskOutput depsBundled = input(topologicalSort(allDeps), OutputTypes.BUNDLED_JS);

        TaskOutput selfTranspiled = input(dependency, OutputTypes.TRANSPILED_JS);
        TaskOutput depsTranspiled = input(allDeps, OutputTypes.TRANSPILED_JS);

        Path webappDirectory = Paths.get(buildContext.getConfig().webappDirectory());
        String scriptFilename = buildContext.getConfig().initialScriptFilename();
        Path scriptFile = webappDirectory.resolve(scriptFilename);
        Path scriptDir = scriptFile.getParent();

        try {
            Files.createDirectories(scriptDir);

            List<Path> orderedBundleFiles = collectBundleFilesInOrder(selfBundled, depsBundled);

            // Watch mode rebuilds into the same directory after every change, and the libraries' bundles and
            // sources (thousands of files) rarely change: copy only what differs from the last build.
            for (Path bundleFile : orderedBundleFiles) {
                copyIfChanged(bundleFile, scriptDir.resolve(bundleFile.getFileName()));
            }

            List<Path> jsZipBundleFiles = bundleJsZipFiles(scriptDir);

            Path sourcesDir = scriptDir.resolve("sources");
            Files.createDirectories(sourcesDir);
            Set<Path> sources = new HashSet<>();

            Stream.concat(selfTranspiled.files().stream(), depsTranspiled.files().stream())
                    .forEach(fe -> {
                        try {
                            Path targetPath = sourcesDir.resolve(fe.getSourcePath()).normalize();
                            Files.createDirectories(targetPath.getParent());
                            copyIfChanged(fe.getAbsolutePath(), targetPath);
                            sources.add(targetPath);
                        } catch (IOException e) {
                            throw new RuntimeException("Failed to copy source file " + fe.getSourcePath(), e);
                        }
                    });

            for (File zipFile : buildContext.getConfig().getJsZip()) {
                extractZipSources(zipFile, sourcesDir, sources);
            }
            deleteStaleSources(sourcesDir, sources);

            List<String> allBundleNames = new ArrayList<>();
            for (Path jsZipBundle : jsZipBundleFiles) {
                allBundleNames.add(jsZipBundle.getFileName().toString());
            }
            for (Path bundleFile : orderedBundleFiles) {
                allBundleNames.add(bundleFile.getFileName().toString());
            }

            generateLoaderScript(scriptFile, allBundleNames);

            copyPublicResources(scriptDir);

        } catch (IOException e) {
            throw new RuntimeException("Failed to assemble BUNDLE_JAR output for " + dependency.key(), e);
        }
    }

    /**
     * The dependencies' non-empty bundles in the order of depsBundled (load order), then this artifact's. Taken from
     * each dependency's own output rather than recognized by path, so they are found wherever its stage lives (the
     * build's cache or sharedCacheDir).
     */
    /**
     * Copies a file unless the target already has its size and modification time (which the copy keeps), so an
     * unchanged file costs one stat instead of a rewrite.
     */
    static void copyIfChanged(Path from, Path to) throws IOException {
        BasicFileAttributes source = Files.readAttributes(from, BasicFileAttributes.class);
        if (Files.isRegularFile(to, LinkOption.NOFOLLOW_LINKS)) {
            BasicFileAttributes target = Files.readAttributes(to, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (target.size() == source.size() && sameTime(target.lastModifiedTime(), source.lastModifiedTime())) {
                return;
            }
        }
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    /**
     * Whether two modification times match to the millisecond. A copied or reset time isn't always stored as
     * precisely as the original (it depends on the JDK and the filesystem), so an exact comparison can fail for a file
     * that didn't change, and it would then be written again on every build.
     */
    static boolean sameTime(FileTime a, FileTime b) {
        return a.toMillis() == b.toMillis();
    }

    /**
     * Deletes the files under sources that this build didn't write (the sources of deleted classes or of a library no
     * longer used), then the directories left empty.
     */
    private static void deleteStaleSources(Path sourcesDir, Set<Path> sources) throws IOException {
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(sourcesDir)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            if (path.equals(sourcesDir)) continue;
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> children = Files.list(path)) {
                    if (children.findAny().isEmpty()) Files.delete(path);
                }
            } else if (!sources.contains(path.normalize())) {
                Files.delete(path);
            }
        }
    }

    private List<Path> collectBundleFilesInOrder(TaskOutput selfBundled, TaskOutput depsBundled) {
        List<Path> ordered = new ArrayList<>();
        Set<Path> added = new HashSet<>();
        for (FileEntry fe : Stream.concat(depsBundled.filter(BUNDLE_JS).files().stream(),
                                          selfBundled.filter(BUNDLE_JS).files().stream()).toList()) {
            Path bundle = fe.getAbsolutePath();
            if (!added.add(bundle)) continue;
            try {
                if (Files.size(bundle) > 0) {
                    ordered.add(bundle);
                }
            } catch (IOException e) {
                ordered.add(bundle);
            }
        }
        return ordered;
    }

    private List<Dependency> topologicalSort(List<Dependency> deps) {
        List<Dependency> result = new ArrayList<>();
        Set<String> resolved = new HashSet<>();
        List<Dependency> remaining = new ArrayList<>(deps);
        remaining.sort(Comparator.comparingInt(d -> d.getDependencies().size()));

        int lastSize = -1;
        while (!remaining.isEmpty() && remaining.size() != lastSize) {
            lastSize = remaining.size();
            for (Iterator<Dependency> it = remaining.iterator(); it.hasNext(); ) {
                Dependency dep = it.next();
                boolean allDepsResolved = dep.getDependencies().stream()
                        .allMatch(d -> resolved.contains(d.key()) || !remaining.contains(d));
                if (allDepsResolved) {
                    it.remove();
                    resolved.add(dep.key());
                    result.add(dep);
                }
            }
        }
        result.addAll(remaining);
        return result;
    }

    private List<Path> bundleJsZipFiles(Path outputDir) throws IOException {
        List<File> jsZips = buildContext.getConfig().getJsZip();
        List<Path> bundleFiles = new ArrayList<>();

        for (File zipFile : jsZips) {
            String safeName = zipFile.getName().replaceAll("[^\\-_a-zA-Z0-9.]", "-")
                    .replaceAll("\\.zip$|\\.jar$", "");
            Path bundleFile = outputDir.resolve(safeName + ClosureBundleTask.BUNDLE_JS_EXTENSION);
            // The bundle depends only on the zip and this plugin, so it is made once per zip, in the build's cache
            Path cached = jsZipBundleCache(zipFile).resolve(bundleFile.getFileName());
            if (!Files.isRegularFile(cached)) {
                Path made = bundleJsZip(zipFile, Files.createTempFile(cached.getParent(), safeName, ".tmp"));
                Files.move(made, cached, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            if (Files.size(cached) == 0) continue;
            copyIfChanged(cached, bundleFile);
            bundleFiles.add(bundleFile);
        }

        return bundleFiles;
    }

    /** The directory for one jsZip's bundle: named by the plugin version and the zip's path, size and time. */
    private Path jsZipBundleCache(File zipFile) throws IOException {
        String key = zipFile.getAbsolutePath() + "|" + zipFile.length() + "|" + zipFile.lastModified();
        String hash = com.google.common.hash.Hashing.sha256().hashString(key, StandardCharsets.UTF_8).toString().substring(0, 16);
        Path dir = buildContext.getOutputDirectory().resolve("jszip-bundles")
                .resolve(Versions.PLUGIN_VERSION).resolve(hash);
        Files.createDirectories(dir);
        return dir;
    }

    /** Writes the zip's sources as one bundle to target; an empty file when the zip has none. */
    private Path bundleJsZip(File zipFile, Path target) throws IOException {
        {
            List<SourceFile> sourceFiles;
            try {
                sourceFiles = FileUtils.readJsZip(zipFile.toPath(), Charset.defaultCharset());
            } catch (IOException e) {
                throw new RuntimeException("Unable to read jsZip " + zipFile, e);
            }

            if (sourceFiles.isEmpty()) return target;

            List<ClosureBundleTask.DependencyInfoAndSource> dependencyInfos = new ArrayList<>();
            Compiler jsCompiler = new ClosureCompiler(System.err);

            for (SourceFile sf : sourceFiles) {
                CompilerInput input = new CompilerInput(sf);
                input.setCompiler(jsCompiler);
                dependencyInfos.add(new ClosureBundleTask.DependencyInfoAndSource(input, input::getCode));
            }

            Set<String> sourceRoots = new HashSet<>();
            for (SourceFile sf : sourceFiles) {
                String name = sf.getName();
                int lastSlash = name.lastIndexOf('/');
                if (lastSlash > 0) {
                    sourceRoots.add(name.substring(0, lastSlash));
                }
            }

            SortedDependencies<ClosureBundleTask.DependencyInfoAndSource> sorter;
            try {
                sorter = new SortedDependencies<>(dependencyInfos);
            } catch (Exception e) {
                throw new RuntimeException("Failed to sort dependencies in jsZip " + zipFile, e);
            }

            ClosureBundler bundler = new ClosureBundler(Transpiler.NULL, new BaseTranspiler(
                    new BaseTranspiler.CompilerSupplier(
                            CompilerOptions.LanguageMode.ECMASCRIPT_NEXT.toFeatureSet().without(FeatureSet.Feature.MODULES),
                            ModuleLoader.ResolutionMode.BROWSER,
                            ImmutableList.copyOf(sourceRoots),
                            ImmutableMap.of()
                    ),
                    ""
            )).useEval(true);

            try (BufferedWriter bundleOut = new BufferedWriter(
                    new OutputStreamWriter(Files.newOutputStream(target), StandardCharsets.UTF_8))) {

                for (ClosureBundleTask.DependencyInfoAndSource info : sorter.getSortedList()) {
                    String code = info.getSource();
                    String name = info.getName();

                    if (Compiler.isFillFileName(name) && code.isEmpty()) continue;

                    bundleOut.append("//").append(name).append("\n");
                    bundler.withPath(name).withSourceUrl("sources/" + name).appendTo(bundleOut, info, code);
                    bundleOut.append("\n");
                }
            }

            return target;
        }
    }

    private void generateLoaderScript(Path scriptFile, List<String> bundleNames) throws IOException {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();

        Map<String, Object> defines = new LinkedHashMap<>(buildContext.getConfig().defines());
        defines.put("goog.ENABLE_DEBUG_LOADER", false);

        String defineLine = "var CLOSURE_UNCOMPILED_DEFINES = " + gson.toJson(defines) + ";\n";

        String intro = "(function() {" +
                "var src = document.currentScript.src;\n" +
                "var lastSlash = src.lastIndexOf('/');\n" +
                "var base = lastSlash === -1 ? '' : src.substr(0, lastSlash + 1);";

        String scriptsArray = gson.toJson(bundleNames);

        String outro = ".forEach(file => {\n" +
                "  var elt = document.createElement('script');\n" +
                "  elt.src = base + file;\n" +
                "  elt.type = 'text/javascript';\n" +
                "  elt.async = false;\n" +
                "  document.head.appendChild(elt);\n" +
                "});" + "})();";

        StringBuilder runtime = new StringBuilder();
        new ClosureBundler().appendRuntimeTo(runtime);

        Files.write(scriptFile, Arrays.asList(
                defineLine,
                intro,
                scriptsArray,
                outro,
                runtime
        ));
    }

    private void copyPublicResources(Path outputDir) {
        TaskOutput selfUnzipped = input(dependency, OutputTypes.UNZIPPED_DEPENDENCIES);
        TaskOutput depsUnzipped = input(getFlattenDependencies(), OutputTypes.UNZIPPED_DEPENDENCIES);

        PathMatcher IN_META_INF_RESOURCES = path -> path.startsWith(Paths.get("META-INF", "resources"));
        PathMatcher IN_PUBLIC = path -> {
            for (Path part : path) {
                if (part.toString().equals("public")) return true;
            }
            return false;
        };

        List<FileEntry> resources = Stream.concat(
                selfUnzipped.filter(IN_META_INF_RESOURCES, IN_PUBLIC).files().stream(),
                depsUnzipped.filter(IN_META_INF_RESOURCES, IN_PUBLIC).files().stream()
        ).toList();

        for (FileEntry resource : resources) {
            try {
                Path outPath = outputDir.resolve(extractPublicResourcePath(resource.getSourcePath()));
                Files.createDirectories(outPath.getParent());
                copyIfChanged(resource.getAbsolutePath(), outPath);
            } catch (IOException e) {
                throw new RuntimeException("Unable to copy resource: " + resource.getSourcePath(), e);
            }
        }
    }

    private Path extractPublicResourcePath(Path p) {
        int publicIndex = -1;
        for (int i = 0; i < p.getNameCount(); i++) {
            if (p.getName(i).toString().equals("public")) {
                publicIndex = i;
                break;
            }
        }
        if (publicIndex >= 0 && publicIndex + 1 < p.getNameCount()) {
            return p.subpath(publicIndex + 1, p.getNameCount());
        }
        if (p.startsWith(Paths.get("META-INF", "resources"))) {
            return p.subpath(2, p.getNameCount());
        }
        return p;
    }

    /**
     * Extracts the zip's sources under sourceMapDir, adding each file to written. An entry is extracted again only when
     * the file's size or time differs from the entry's (an extracted file gets the entry's time).
     */
    private void extractZipSources(File zipFile, Path sourceMapDir, Set<Path> written) throws IOException {
        Path root = sourceMapDir.normalize();
        try (ZipFile zf = new ZipFile(zipFile)) {
            String commonPrefix = findCommonPrefix(zf);
            if (commonPrefix == null) return;
            String prefix = commonPrefix.isEmpty() ? "" : commonPrefix + "/";

            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (!name.startsWith(prefix)) continue;
                String relative = name.substring(prefix.length());
                Path target = root.resolve(relative).normalize();
                FileTime time = entry.getLastModifiedTime();
                if (target.startsWith(root) && time != null
                        && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    BasicFileAttributes existing = Files.readAttributes(target, BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
                    if (existing.size() == entry.getSize() && sameTime(existing.lastModifiedTime(), time)) {
                        written.add(target);
                        continue;
                    }
                }
                // Validates the entry's path (no escaping sourceMapDir) before writing
                FileUtils.extractZipEntry(zf, entry, sourceMapDir, relative);
                if (time != null) {
                    Files.setLastModifiedTime(target, time);
                }
                written.add(target);
            }
        }
    }

    private String findCommonPrefix(ZipFile zf) {
        String commonDir = null;
        Enumeration<? extends ZipEntry> entries = zf.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) continue;
            String name = entry.getName();
            String dir = name.contains("/") ? name.substring(0, name.lastIndexOf('/')) : "";
            if (commonDir == null) {
                commonDir = dir;
            } else {
                while (!commonDir.isEmpty() && !dir.startsWith(commonDir)) {
                    int lastSlash = commonDir.lastIndexOf('/');
                    commonDir = lastSlash >= 0 ? commonDir.substring(0, lastSlash) : "";
                }
            }
        }
        return commonDir;
    }
}
