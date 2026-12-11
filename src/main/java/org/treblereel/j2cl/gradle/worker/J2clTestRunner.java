package org.treblereel.j2cl.gradle.worker;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.google.javascript.jscomp.CompilationLevel;
import com.google.javascript.jscomp.Compiler;
import com.google.javascript.jscomp.CompilerOptions;
import com.google.javascript.jscomp.DependencyOptions;
import com.google.javascript.jscomp.JSError;
import com.google.javascript.jscomp.Result;
import com.google.javascript.jscomp.SourceFile;
import com.google.javascript.rhino.StaticSourceFile;
import com.sun.net.httpserver.HttpServer;
import org.htmlunit.BrowserVersion;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.htmlunit.HtmlUnitDriver;
import org.openqa.selenium.logging.LogType;
import org.openqa.selenium.logging.LoggingPreferences;
import org.openqa.selenium.support.ui.FluentWait;
import org.treblereel.j2cl.plugin.TestHttpServer;
import org.treblereel.j2cl.plugin.config.BuildConfig;
import org.treblereel.j2cl.plugin.context.BuildContext;
import org.treblereel.j2cl.plugin.context.ReactorCacheInvalidation;
import org.treblereel.j2cl.plugin.log.BuildLog;
import org.treblereel.j2cl.plugin.model.Dependency;
import org.treblereel.j2cl.plugin.model.SourceDependency;
import org.treblereel.j2cl.plugin.task.OutputTypes;
import org.treblereel.j2cl.plugin.task.TaskInput;
import org.treblereel.j2cl.plugin.task.TaskInputFactory;
import org.treblereel.j2cl.plugin.tools.AptPath;
import org.treblereel.j2cl.plugin.tools.ClosureCompiler;
import org.treblereel.j2cl.plugin.tools.ClosureCompilerWarningsGuard;
import org.treblereel.j2cl.plugin.tools.JavacInternals;
import org.treblereel.j2cl.plugin.tools.ServiceFileReader;
import org.treblereel.j2cl.plugin.utils.FileUtils;
import org.treblereel.j2cl.plugin.xbt.XtbResolver;

/**
 * Compiles and runs the project's J2CL tests from a {@link CompileRequest} with a {@link CompileRequest#test} section:
 * the Gradle-free equivalent of the Maven plugin's {@code TestJ2clPluginMojo.execute()}.
 *
 * <ol>
 *   <li>The test sources are transpiled, with junit-processor generating a test suite per {@code @J2clTestInput}
 *       class and listing them in {@code test_summary.json}.</li>
 *   <li>Each suite is compiled with Closure (or, for WASM, gets a loader for the module) into an HTML page.</li>
 *   <li>Each page runs in HtmlUnit or Chrome; {@code G_testRunner} reports whether it passed.</li>
 * </ol>
 */
public final class J2clTestRunner {

    private static final PathMatcher JS_SOURCES = p -> p.getFileName().toString().endsWith(".js");
    private static final PathMatcher NATIVE_JS = p -> p.getFileName().toString().endsWith(".native.js");
    private static final PathMatcher EXTERNS_JS = p -> p.getFileName().toString().endsWith(".externs.js");
    private static final Path META_INF = Path.of("META-INF");
    private static final Path META_INF_EXTERNS = META_INF.resolve("externs");
    private static final PathMatcher IN_META_INF = path -> path.startsWith(META_INF);
    private static final PathMatcher EXTERNS = path -> path.startsWith(META_INF_EXTERNS) || EXTERNS_JS.matches(path);
    private static final PathMatcher PLAIN_JS_SOURCES = path -> !IN_META_INF.matches(path)
            && JS_SOURCES.matches(path) && !NATIVE_JS.matches(path) && !EXTERNS_JS.matches(path);

    private final CompileRequest request;
    private final CompileRequest.Test test;
    private final BuildLog log;
    private final J2clCompiler compiler;

    public J2clTestRunner(CompileRequest request, BuildLog log) {
        this.request = Objects.requireNonNull(request);
        this.test = Objects.requireNonNull(request.test, "not a test request");
        this.log = Objects.requireNonNull(log);
        this.compiler = new J2clCompiler(request, log);
    }

    /** Runs the tests and writes the request's results file and JUnit reports. */
    public static void runAndReport(CompileRequest request, BuildLog log) {
        J2clTestRunner runner = new J2clTestRunner(request, log);
        TestResults results = TestResults.of(runner.run().values());
        results.notRun.addAll(runner.notRun);
        Path reports = Path.of(request.test.reportsDir);
        try {
            if (Files.isDirectory(reports)) {
                try (Stream<Path> old = Files.list(reports)) {
                    for (Path file : (Iterable<Path>) old::iterator) {
                        Files.deleteIfExists(file);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to clear " + reports, e);
        }
        results.writeJUnitReports(reports);
        Json.write(Path.of(request.test.resultsFile), results);
    }

    /** The test classes compiled but not run, with {@code skipRun}. */
    private final List<String> notRun = new ArrayList<>();

    /** The outcome of each test class, by class name; empty when the project has no tests or they're not run. */
    public Map<String, TestResult> run() {
        JavacInternals.openToPlugin();
        TaskInput.clearCache();

        boolean wasm = compiler.isWasm();
        Path webappDirectory = Path.of(request.webappDirectory);
        try {
            Files.createDirectories(webappDirectory);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create " + webappDirectory, e);
        }

        List<AptPath> testProcessors = new ArrayList<>();
        File junitProcessor = new File(test.junitProcessor);
        try {
            testProcessors.add(new AptPath(junitProcessor,
                    new ArrayList<>(ServiceFileReader.readProcessors(junitProcessor.toPath()))));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the junit-processor service file", e);
        }
        test.processorClasspath.forEach(jar -> testProcessors.add(new AptPath(new File(jar), List.of())));

        Map<String, String> processorArgs = new LinkedHashMap<>(request.annotationProcessorsArgs);
        processorArgs.put("testPlatform", wasm ? "WASM" : "CLOSURE");
        List<String> wasmEntryPoints = wasm ? List.of(".*_Adapter#.*") : request.wasmEntryPoints;
        BuildConfig config = compiler.buildConfig(J2clCompiler.files(request.jsZips), processorArgs, testProcessors,
                wasmEntryPoints);

        try (BuildContext context = new BuildContext(compiler.projectDir(), Path.of(request.cacheDir), config)) {
            if (request.configurationCacheDir != null) {
                context.setConfigurationDirectory(Path.of(request.configurationCacheDir));
            }
            compiler.configureSharedCache(context);
            SourceDependency testModule = compiler.root(context);
            if (testModule.getSourcePaths().isEmpty()) {
                log.info("No test sources found, skipping test execution");
                return Map.of();
            }

            // Phase 1: transpile the tests; junit-processor writes the suites and their summary.
            ReactorCacheInvalidation.invalidate(testModule, context);
            TaskInputFactory.create(testModule, context,
                    wasm ? OutputTypes.WASM_OPTIMIZED : OutputTypes.TRANSPILED_JS, log).runTask().join();

            Path bytecode = context.stagePath(testModule, OutputTypes.BYTECODE);
            List<String> generatedTests = readTestSummary(bytecode.resolve("test_summary.json"));
            if (generatedTests.isEmpty()) {
                log.info("No @J2clTestInput tests found");
                return Map.of();
            }
            log.info("Discovered " + generatedTests.size() + " test(s)");

            // Phase 2: one page per test class.
            if (wasm) {
                compileWasmTests(testModule, context, config, generatedTests, bytecode);
            } else {
                compileClosureTests(testModule, context, config, generatedTests, bytecode,
                        flattenDependencies(testModule));
            }

            // Phase 3: run them.
            if (test.skipRun) {
                generatedTests.stream().map(J2clTestRunner::testClass).forEach(notRun::add);
                return Map.of();
            }
            return runTests(generatedTests, webappDirectory);
        }
    }

    /** A test class's result: whether it passed and what the browser logged. */
    public record TestResult(String testClass, boolean passed, String message, String log, long millis) {
    }

    private static List<String> readTestSummary(Path summary) {
        if (!Files.exists(summary)) {
            return List.of();
        }
        try (Reader reader = Files.newBufferedReader(summary)) {
            Map<String, String[]> json = new Gson().fromJson(reader,
                    new TypeToken<Map<String, String[]>>() { }.getType());
            String[] tests = json == null ? null : json.get("tests");
            return tests == null ? List.of() : List.of(tests);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + summary, e);
        }
    }

    private static String testClass(String generatedTest) {
        return withoutJsSuffix(generatedTest).replace("/", ".");
    }

    private static String withoutJsSuffix(String generatedTest) {
        return generatedTest.substring(0, generatedTest.length() - 3);
    }

    private String testScriptFilename(String testClass) {
        String script = request.initialScriptFilename;
        return script.substring(0, script.lastIndexOf(".js")) + "-" + testClass + ".js";
    }

    private static Path requireTestArtifact(Path file, String testClass) {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IllegalStateException("Required artifact for discovered test " + testClass
                    + " is missing or unreadable: " + file);
        }
        return file;
    }

    // --- Closure -----------------------------------------------------------------------------------------------

    private void compileClosureTests(SourceDependency testModule, BuildContext context, BuildConfig config,
                                     List<String> generatedTests, Path bytecode, List<Dependency> allDeps) {
        var futures = allDeps.stream()
                .map(dep -> TaskInputFactory.create(dep, context, OutputTypes.TRANSPILED_JS, log).runTask())
                .toList();
        futures.forEach(java.util.concurrent.CompletableFuture::join);

        for (String generatedTest : generatedTests) {
            String testClass = testClass(generatedTest);
            log.info("Compiling test: " + testClass);
            Path testSuite = requireTestArtifact(bytecode.resolve(withoutJsSuffix(generatedTest) + ".testsuite"),
                    testClass);
            try {
                Path suiteDir = Files.createTempDirectory("j2cl-test-" + testClass);
                Path testJs = suiteDir.resolve(withoutJsSuffix(generatedTest) + ".js");
                Files.createDirectories(testJs.getParent());
                Files.copy(testSuite, testJs);

                String script = testScriptFilename(testClass);
                List<SourceFile> inputs = collectJsSources(context, testModule, allDeps, suiteDir, config);
                List<SourceFile> externs = loadExterns();
                collectExterns(context, testModule, externs);
                for (Dependency dependency : allDeps) {
                    collectExterns(context, dependency, externs);
                }

                Compiler closure = new ClosureCompiler();
                Result result = closure.compile(externs, inputs, closureOptions());
                if (!result.success) {
                    for (JSError error : result.errors) {
                        log.error(error.toString());
                    }
                    throw new IllegalStateException("Closure compilation failed for test: " + testClass);
                }
                writeTestPage(script, closure.toSource());
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to compile test: " + testClass, e);
            }
        }
    }

    private List<SourceFile> collectJsSources(BuildContext context, SourceDependency testModule, List<Dependency> allDeps,
                                              Path suiteDir, BuildConfig config) throws IOException {
        List<SourceFile> inputs = new ArrayList<>();
        // junit-runtime's JavaScript is in its JS zip as well; its unzipped copy would duplicate the modules.
        Set<String> coveredByJsZips = new HashSet<>();
        for (Dependency dependency : allDeps) {
            if ("junit-runtime".equals(dependency.artifactId())) {
                coveredByJsZips.add(dependency.key());
            }
        }
        collectJs(suiteDir, inputs);
        collectJs(context.stagePath(testModule, OutputTypes.TRANSPILED_JS), inputs);
        collectJs(context.stagePath(testModule, OutputTypes.UNZIPPED_DEPENDENCIES), inputs);
        for (Dependency dependency : allDeps) {
            collectJs(context.stagePath(dependency, OutputTypes.TRANSPILED_JS), inputs);
            if (!coveredByJsZips.contains(dependency.key())) {
                collectJs(context.stagePath(dependency, OutputTypes.UNZIPPED_DEPENDENCIES), inputs);
            }
        }
        for (File jsZip : config.getJsZip()) {
            inputs.addAll(FileUtils.readJsZip(jsZip.toPath(), Charset.defaultCharset()));
        }
        return inputs;
    }

    private static void collectJs(Path dir, List<SourceFile> inputs) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> PLAIN_JS_SOURCES.matches(dir.relativize(p)))
                    .forEach(p -> inputs.add(SourceFile.fromFile(p.toString())));
        }
    }

    private static void collectExterns(BuildContext context, Dependency dependency, List<SourceFile> externs)
            throws IOException {
        Path dir = context.stagePath(dependency, OutputTypes.UNZIPPED_DEPENDENCIES);
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> EXTERNS.matches(dir.relativize(path)))
                    .forEach(path -> externs.add(SourceFile.fromFile(path.toString())));
        }
    }

    private CompilerOptions closureOptions() {
        CompilerOptions options = new CompilerOptions();
        options.setJ2clMinifierEnabled(true);
        options.setJ2clPass(CompilerOptions.J2clPassMode.AUTO);
        options.setEnvironment(CompilerOptions.Environment.valueOf(request.env));
        options.setClosurePass(true);
        options.setLanguageIn(CompilerOptions.LanguageMode.ECMASCRIPT_NEXT);
        options.setLanguageOut(CompilerOptions.LanguageMode.fromString(request.languageOut));
        options.addWarningsGuard(new ClosureCompilerWarningsGuard());
        options.setRemoveJ2clAsserts(!request.checkAssertions);

        TreeMap<String, Object> defines = new TreeMap<>(request.defines);
        if (!request.checkAssertions) {
            defines.put("jre.checks.checkLevel", "MINIMAL");
        }
        options.setDefineReplacements(defines);

        CompilationLevel level = CompilationLevel.fromString(request.compilationLevel);
        if (level != null) {
            level.setOptionsForCompilationLevel(options);
            XtbResolver.applyDefaultMessageBundle(options, level);
        } else {
            CompilationLevel.BUNDLE.setOptionsForCompilationLevel(options);
        }
        // The J2CL JUnit runtime finds adapter methods by their JavaScript names (test*, setUp, tearDown, ...);
        // keep them under ADVANCED, like Closure's --export_test_functions.
        options.setExportTestFunctions(true);
        options.setSkipNonTranspilationPasses(false);
        options.setClosurePass(true);
        options.setDependencyOptions(DependencyOptions.sortOnly());

        XtbResolver.applyTranslations(options, compiler.translations(), new TreeMap<>(request.defines),
                compiler.projectDir().toFile(), List.of(), log);
        return options;
    }

    // --- WASM --------------------------------------------------------------------------------------------------

    private void compileWasmTests(SourceDependency testModule, BuildContext context, BuildConfig config,
                                  List<String> generatedTests, Path bytecode) {
        String baseName = request.initialScriptFilename.replace(".js", "");
        Path optimized = context.stagePath(testModule, OutputTypes.WASM_OPTIMIZED);
        Path wasmFile = optimized.resolve(baseName + ".wasm");
        if (!Files.exists(wasmFile)) {
            throw new IllegalStateException("WASM output not found: " + wasmFile);
        }
        Path webappDirectory = Path.of(request.webappDirectory);
        try {
            Path target = webappDirectory.resolve(baseName + ".wasm");
            Files.createDirectories(target.getParent());
            Files.copy(wasmFile, target, StandardCopyOption.REPLACE_EXISTING);
            Path sourceMap = optimized.resolve(baseName + ".wasm.map");
            if (Files.exists(sourceMap)) {
                Files.copy(sourceMap, webappDirectory.resolve(baseName + ".wasm.map"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to copy the WASM output", e);
        }

        String wasmPath = Path.of(baseName).getFileName() + ".wasm";
        String moduleName = "test.wasm.module";
        for (String generatedTest : generatedTests) {
            String testClass = testClass(generatedTest);
            log.info("Compiling WASM test harness: " + testClass);
            Path testSuite = requireTestArtifact(bytecode.resolve(withoutJsSuffix(generatedTest) + ".testsuite"),
                    testClass);
            try {
                Path suiteDir = Files.createTempDirectory("j2cl-wasm-test-" + testClass);
                String suite = Files.readString(testSuite, StandardCharsets.UTF_8)
                        .replace("REPLACEMENT_MODULE_NAME_PLACEHOLDER", moduleName)
                        .replace("REPLACEMENT_BUILD_PATH_PLACEHOLDER", wasmPath);
                Path testJs = suiteDir.resolve(withoutJsSuffix(generatedTest) + ".js");
                Files.createDirectories(testJs.getParent());
                Files.writeString(testJs, suite, StandardCharsets.UTF_8);

                Path importsJs = context.stagePath(testModule, OutputTypes.WASM_BUNDLED).resolve("imports.js.txt");
                String imports = Files.exists(importsJs) ? Files.readString(importsJs, StandardCharsets.UTF_8) : "";
                Files.writeString(suiteDir.resolve("wasm_module_loader.js"), wasmModuleLoader(moduleName, imports),
                        StandardCharsets.UTF_8);

                List<SourceFile> inputs = new ArrayList<>();
                collectJs(suiteDir, inputs);
                for (File jsZip : config.getJsZip()) {
                    inputs.addAll(FileUtils.readJsZip(jsZip.toPath(), Charset.defaultCharset()));
                }
                Compiler closure = new ClosureCompiler();
                Result result = closure.compile(loadExterns(), inputs, wasmClosureOptions());
                if (!result.success) {
                    for (JSError error : result.errors) {
                        log.error(error.toString());
                    }
                    throw new IllegalStateException("Closure compilation failed for WASM test: " + testClass);
                }
                writeTestPage(testScriptFilename(testClass), closure.toSource());
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to compile WASM test: " + testClass, e);
            }
        }
    }

    private static String wasmModuleLoader(String moduleName, String imports) {
        return "goog.module('" + moduleName + "');\n"
                + "\n"
                + imports + "\n"
                + "\n"
                + "const options = { 'builtins': ['js-string'], 'importedStringConstants': \"'\" };\n"
                + "\n"
                + "async function instantiateStreaming(urlOrResponse) {\n"
                + "  const response = typeof urlOrResponse == 'string' ? fetch(urlOrResponse) : urlOrResponse;\n"
                + "  const {instance} = await WebAssembly.instantiateStreaming(response, getImports(), options);\n"
                + "  return instance;\n"
                + "}\n"
                + "\n"
                + "exports = {instantiateStreaming};\n";
    }

    private CompilerOptions wasmClosureOptions() {
        CompilerOptions options = new CompilerOptions();
        options.setClosurePass(true);
        options.setEnvironment(CompilerOptions.Environment.valueOf(request.env));
        options.setLanguageIn(CompilerOptions.LanguageMode.ECMASCRIPT_NEXT);
        options.setLanguageOut(CompilerOptions.LanguageMode.ECMASCRIPT5);
        options.addWarningsGuard(new ClosureCompilerWarningsGuard());
        options.setDependencyOptions(DependencyOptions.sortOnly());
        CompilationLevel.SIMPLE_OPTIMIZATIONS.setOptionsForCompilationLevel(options);
        return options;
    }

    // --- Shared ------------------------------------------------------------------------------------------------

    private static List<SourceFile> loadExterns() {
        try (InputStream in = J2clTestRunner.class.getClassLoader().getResourceAsStream("externs.zip")) {
            if (in == null) {
                throw new IllegalStateException("Failed to find externs.zip on the classpath");
            }
            List<SourceFile> externs = new ArrayList<>();
            try (ZipInputStream zip = new ZipInputStream(in, Charset.defaultCharset())) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (!entry.getName().endsWith(".js")) {
                        continue;
                    }
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    zip.transferTo(buffer);
                    externs.add(SourceFile.fromCode(entry.getName(), buffer.toString(StandardCharsets.UTF_8),
                            StaticSourceFile.SourceKind.EXTERN));
                }
            }
            return externs;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load externs", e);
        }
    }

    /** Writes the compiled test and the HTML page that loads it. */
    private void writeTestPage(String script, String source) throws IOException {
        Path js = Path.of(request.webappDirectory).resolve(script);
        Files.createDirectories(js.getParent());
        Files.writeString(js, source, StandardCharsets.UTF_8);
        String template;
        try (InputStream in = Objects.requireNonNull(J2clTestRunner.class.getResourceAsStream("/junit.html"))) {
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.writeString(htmlPage(js), template.replace("<TEST_SCRIPT>", js.getFileName().toString()),
                StandardCharsets.UTF_8);
    }

    private static Path htmlPage(Path js) {
        return js.resolveSibling(js.getFileName().toString().replace(".js", ".html"));
    }

    private static List<Dependency> flattenDependencies(Dependency root) {
        Set<Dependency> processed = new LinkedHashSet<>();
        Queue<Dependency> queue = new LinkedList<>(root.getDependencies());
        while (!queue.isEmpty()) {
            Dependency current = queue.poll();
            if (processed.add(current)) {
                queue.addAll(current.getDependencies());
            }
        }
        return new ArrayList<>(processed);
    }

    // --- Running -----------------------------------------------------------------------------------------------

    private Map<String, TestResult> runTests(List<String> generatedTests, Path webappDirectory) {
        Map<String, TestResult> results = new LinkedHashMap<>();
        HttpServer server = null;
        WebDriver driver = null;
        try {
            server = TestHttpServer.create(webappDirectory);
            server.start();
            int port = server.getAddress().getPort();
            driver = createBrowser();

            for (String generatedTest : generatedTests) {
                String testClass = testClass(generatedTest);
                Path js = webappDirectory.resolve(testScriptFilename(testClass));
                Path html = requireTestArtifact(htmlPage(js), testClass);
                requireTestArtifact(js, testClass);
                String url = "http://127.0.0.1:" + port + "/"
                        + webappDirectory.relativize(html).toString().replace(File.separator, "/");

                log.info("Test started: " + testClass);
                long start = System.currentTimeMillis();
                StringBuilder browserLog = new StringBuilder();
                try {
                    resetBrowser(driver);
                    driver.get(url);
                    new FluentWait<>(driver)
                            .withTimeout(Duration.ofSeconds(test.timeoutSeconds))
                            .withMessage("Test failed to finish before timeout: " + testClass)
                            .pollingEvery(Duration.ofMillis(100))
                            .until(J2clTestRunner::isFinished);
                    boolean passed = isSuccess(driver);
                    collectLog(driver, browserLog, !passed);
                    if (!passed) {
                        String report = report(driver);
                        if (!report.isBlank()) {
                            log.error(report);
                            browserLog.append(report).append('\n');
                        }
                    }
                    long millis = System.currentTimeMillis() - start;
                    if (passed) {
                        log.info("Test passed: " + testClass);
                        results.put(testClass, new TestResult(testClass, true, null, browserLog.toString(), millis));
                    } else {
                        log.error("Test failed: " + testClass);
                        results.put(testClass, new TestResult(testClass, false, "Test failed: " + testClass,
                                browserLog.toString(), millis));
                    }
                } catch (RuntimeException e) {
                    collectLog(driver, browserLog, true);
                    log.error("Test failed: " + testClass);
                    log.error(clean(e.getMessage()));
                    results.put(testClass, new TestResult(testClass, false, clean(e.getMessage()),
                            browserLog.toString(), System.currentTimeMillis() - start));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to serve the tests", e);
        } finally {
            if (server != null) {
                server.stop(0);
            }
            if (driver != null) {
                driver.quit();
            }
        }
        return results;
    }

    private WebDriver createBrowser() {
        if ("chrome".equalsIgnoreCase(test.webdriver)) {
            ChromeOptions options = new ChromeOptions();
            options.addArguments("--headless=new", "--window-size=1920,1200", "--no-sandbox",
                    "--disable-dev-shm-usage");
            LoggingPreferences logging = new LoggingPreferences();
            logging.enable(LogType.BROWSER, Level.ALL);
            options.setCapability("goog:loggingPrefs", logging);
            return new ChromeDriver(options);
        } else if ("htmlunit".equalsIgnoreCase(test.webdriver)) {
            HtmlUnitDriver driver = new HtmlUnitDriver(BrowserVersion.BEST_SUPPORTED, true);
            driver.getWebClient().getOptions().setFetchPolyfillEnabled(true);
            return driver;
        }
        throw new IllegalArgumentException("Unsupported webdriver: " + test.webdriver
                + " (use htmlunit or chrome)");
    }

    /** Adds the browser's log to {@code out}, and to the build log: as errors when the test failed. */
    private void collectLog(WebDriver driver, StringBuilder out, boolean failed) {
        try {
            boolean chrome = "chrome".equalsIgnoreCase(test.webdriver);
            driver.manage().logs().get(LogType.BROWSER).getAll().forEach(entry -> {
                // Chrome prefixes each message with its source location and quotes it; HtmlUnit doesn't.
                String message = chrome ? clean(entry.getMessage()) : entry.getMessage();
                out.append(message).append('\n');
                if (failed && Level.SEVERE.equals(entry.getLevel())) {
                    log.error(message);
                } else {
                    log.info(message);
                }
            });
        } catch (RuntimeException ignored) {
            // Not every driver keeps a browser log.
        }
    }

    private static void resetBrowser(WebDriver driver) {
        try {
            driver.manage().logs().get(LogType.BROWSER).getAll();
        } catch (RuntimeException ignored) {
            // Not every driver keeps a browser log.
        }
        try {
            driver.manage().deleteAllCookies();
        } catch (RuntimeException ignored) {
            // Nothing to delete.
        }
        driver.get("about:blank");
    }

    private static boolean isSuccess(WebDriver driver) {
        return (Boolean) ((JavascriptExecutor) driver).executeScript("return window.G_testRunner.isSuccess()");
    }

    /** Closure's report of the run, with each failure's message and stack; empty when the runner has none. */
    private static String report(WebDriver driver) {
        try {
            Object report = ((JavascriptExecutor) driver).executeScript(
                    "return window.G_testRunner && window.G_testRunner.getReport"
                            + " ? window.G_testRunner.getReport(true) : ''");
            return report == null ? "" : report.toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static boolean isFinished(WebDriver driver) {
        return (Boolean) ((JavascriptExecutor) driver).executeScript(
                "return !!(window.G_testRunner && window.G_testRunner.isFinished())");
    }

    private static String clean(String input) {
        if (input == null) {
            return "";
        }
        String text = input.contains("\"") ? input.substring(input.indexOf('"')) : input;
        return text.replace("\"", "").replace("\\n", "\n").replace("\\u003C", "<");
    }
}
