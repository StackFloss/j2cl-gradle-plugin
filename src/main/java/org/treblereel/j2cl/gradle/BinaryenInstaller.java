package org.treblereel.j2cl.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import org.gradle.api.GradleException;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.logging.Logger;

/**
 * Downloads Binaryen's release for this machine from its GitHub releases and unpacks {@code wasm-opt} (and the
 * library it links against) into a directory shared by every build of the Gradle user home. Each version and
 * platform is downloaded once; the archive is checked against its SHA-256 before anything is unpacked.
 */
final class BinaryenInstaller {

    /** The Binaryen release the plugin uses by default, as the Maven plugin's CI. */
    static final String DEFAULT_VERSION = "125";
    static final String DEFAULT_DOWNLOAD_URL = "https://github.com/WebAssembly/binaryen/releases/download";

    /** SHA-256 of the default version's archives, by platform, from the release's published digests. */
    private static final Map<String, String> CHECKSUMS = Map.of(
            "aarch64-linux", "d0382de3c189a7cbb9fdda93e2966f4557f6a00f201e2c4937c27ca01cead4fc",
            "x86_64-linux", "7c3bc16599c8274a04d34a504fe4be2047884f900e0e2da2f6fb9cd667183be4",
            "arm64-macos", "28bab047c4ce845c5c1da111222ffee5fafcec0bbedd046ad8b3dcae0fd57076",
            "x86_64-macos", "72a98df1bfb81dd1e241d2b022e15c72edbd49e29d84abc6a1129c7d083072dd",
            "arm64-windows", "eebde647c9f24bcd3b8988891ef3f3ab404877aa1317c868a7c39824ccacca0d",
            "x86_64-windows", "7d20f9f22ee1d1a195aecccb21390f8c599b5025219520c7c9f04673b39d2c20");

    private static final String COMPLETE = ".complete";

    private final ArchiveOperations archives;
    private final FileSystemOperations files;
    private final Logger logger;

    BinaryenInstaller(ArchiveOperations archives, FileSystemOperations files, Logger logger) {
        this.archives = archives;
        this.files = files;
        this.logger = logger;
    }

    /** Binaryen's platform name for this machine, as in its release archives, e.g. {@code arm64-macos}. */
    static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String system;
        if (os.contains("mac")) {
            system = "macos";
        } else if (os.contains("windows")) {
            system = "windows";
        } else if (os.contains("linux")) {
            system = "linux";
        } else {
            throw new GradleException("Binaryen has no release for " + System.getProperty("os.name")
                    + ". Install it and set j2cl.wasmOpt to its wasm-opt.");
        }
        boolean arm = arch.equals("aarch64") || arch.equals("arm64");
        if (!arm && !arch.equals("amd64") && !arch.equals("x86_64")) {
            throw new GradleException("Binaryen has no release for " + arch + ". Install it and set "
                    + "j2cl.wasmOpt to its wasm-opt.");
        }
        String cpu = arm ? (system.equals("linux") ? "aarch64" : "arm64") : "x86_64";
        return cpu + "-" + system;
    }

    /**
     * The {@code wasm-opt} of Binaryen {@code version} under {@code root}, downloading it first if needed.
     *
     * @param offline Gradle's {@code --offline}: fail instead of downloading
     */
    Path install(Path root, String version, String downloadUrl, boolean offline) {
        String platform = platform();
        String name = "binaryen-version_" + version + "-" + platform;
        Path home = root.resolve(name);
        Path wasmOpt = home.resolve("bin").resolve(platform.endsWith("windows") ? "wasm-opt.exe" : "wasm-opt");
        if (Files.exists(home.resolve(COMPLETE))) {
            return wasmOpt;
        }
        // Projects of one build install from several threads, other builds from other processes.
        synchronized (BinaryenInstaller.class) {
            try {
                Files.createDirectories(root);
                try (FileChannel channel = FileChannel.open(root.resolve(name + ".lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     FileLock ignored = channel.lock()) {
                    if (!Files.exists(home.resolve(COMPLETE))) {
                        if (offline) {
                            throw new GradleException("Binaryen " + version + " isn't downloaded yet and Gradle is "
                                    + "offline. Run once without --offline, or set j2cl.wasmOpt to an installed "
                                    + "wasm-opt.");
                        }
                        download(root, home, name, version, platform, downloadUrl);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Could not install Binaryen into " + root, e);
            }
        }
        return wasmOpt;
    }

    private void download(Path root, Path home, String name, String version, String platform, String downloadUrl)
            throws IOException {
        String base = downloadUrl.endsWith("/") ? downloadUrl : downloadUrl + "/";
        String url = base + "version_" + version + "/" + name + ".tar.gz";
        Path work = Files.createTempDirectory(root, name + "-");
        try {
            logger.lifecycle("Downloading Binaryen {} for {} from {}", version, platform, url);
            Path archive = work.resolve(name + ".tar.gz");
            fetch(url, archive);
            String expected = DEFAULT_VERSION.equals(version) ? CHECKSUMS.get(platform) : null;
            if (expected == null) {
                // Another version: the checksum the release publishes beside the archive.
                Path checksumFile = work.resolve(name + ".tar.gz.sha256");
                fetch(url + ".sha256", checksumFile);
                expected = Files.readString(checksumFile, StandardCharsets.US_ASCII).trim().split("\\s+")[0];
            }
            String actual = sha256(archive);
            if (!actual.equalsIgnoreCase(expected)) {
                throw new GradleException("The Binaryen archive " + url + " has SHA-256 " + actual + ", expected "
                        + expected + ".");
            }
            Path unpacked = work.resolve("unpacked");
            files.copy(spec -> {
                spec.from(archives.tarTree(archives.gzip(archive.toFile())));
                // wasm-opt and the shared libraries it may link against (lib/ on macOS, DLLs on Windows).
                spec.include("*/bin/wasm-opt", "*/bin/wasm-opt.exe", "*/bin/*.dll", "*/lib/**");
                spec.into(unpacked);
            });
            Path top = unpacked.resolve("binaryen-version_" + version);
            if (!Files.isDirectory(top.resolve("bin"))) {
                throw new GradleException("No bin directory in the Binaryen archive " + url);
            }
            Files.writeString(top.resolve(COMPLETE), url + "\n" + actual + "\n");
            deleteRecursively(home);
            Files.move(top, home, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            deleteRecursively(work);
        }
    }

    private static void fetch(String url, Path target) throws IOException {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).GET().build();
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new GradleException("Could not download " + url + ": HTTP " + response.statusCode());
                }
                Files.copy(body, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GradleException("Interrupted while downloading " + url, e);
        }
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int read; (read = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            for (Path p : (Iterable<Path>) walk.sorted(java.util.Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }
}
