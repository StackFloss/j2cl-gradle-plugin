# J2CL Gradle Plugin

Gradle plugin that transpiles Java to JavaScript or WebAssembly with [J2CL](https://github.com/google/j2cl),
the Closure Compiler and Binaryen. It is a Gradle port of the Maven plugin
[treblereel/j2cl-maven-plugin-ng](https://github.com/treblereel/j2cl-maven-plugin-ng); see `NOTICE`.

## Usage

The plugin is published to Maven Central, which Gradle doesn't search for plugins by default. Add it to the
plugin repositories in `settings.gradle`, and give the version there once for every project of the build:

```groovy
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        id 'com.stackfloss.j2cl' version '0.1.1'
        id 'com.stackfloss.j2cl.library' version '0.1.1'
    }
}
```

```groovy
// The application
plugins {
    id 'com.stackfloss.j2cl'
}

dependencies {
    implementation project(':lib')
}

j2cl {
    compilationLevel = 'ADVANCED_OPTIMIZATIONS' // or BUNDLE_JAR, SIMPLE_OPTIMIZATIONS, WHITESPACE_ONLY
    backend = 'CLOSURE'                         // or WASM: see below for Binaryen
    defines.put('goog.LOCALE', 'fr')
}
```

```groovy
// Every project the application depends on at runtime: J2CL transpiles it from source
plugins {
    id 'com.stackfloss.j2cl.library'
}
```

`./gradlew assemble` (or `j2clCompile`) writes the application to `build/j2cl/webapp`.

### Variants (e.g. one build per locale)

Closure writes translated messages into the JavaScript, so each locale is a compilation of its own. The project
names its locales and supplies their XTB files; each variant gets a task `j2clCompile<Name>`, run by `assemble`:

```groovy
j2cl {
    variants {
        fr {
            defines.put('goog.LOCALE', 'fr')          // added to j2cl.defines
            translationsFile = file('messages_fr.xtb') // or translationsAuto = true
        }
        de {
            defines.put('goog.LOCALE', 'de')
            translationsAuto = true
        }
    }
}
```

A variant writes to `build/j2cl/webapp-<name>` by default and can also set `compilationLevel`,
`initialScriptFilename`, `webappDirectory`, `enableSourcemaps`, `languageOut`, `checkAssertions`,
`rewritePolyfills` and `env`; what it leaves unset comes from `j2cl { }`. Give each variant its own
`webappDirectory`: Gradle can't track tasks that share an output directory.

The variants share `j2clCompile`'s transpiled modules, so a change is transpiled once and only the Closure steps run
per variant. The exception is modules whose annotation processors read a define, and the modules that depend on
them: the defines are passed to processors as options, so a variant transpiles those itself. A processor's options
are the ones it declares in `getSupportedOptions()`; a processor that reads an option it doesn't declare (javac warns
that the option "was not recognized by any processor") won't be rerun when that option changes.

Each variant also gets `j2clTest<Name>`, the tests with the variant's defines, translations, `checkAssertions`,
`rewritePolyfills` and `env`. The variant tests share `j2clTest`'s transpiled tests in the same way. With
`tests = true` in the variant, `check` runs it:

```groovy
j2cl {
    variants {
        fr {
            tests = true
            defines.put('goog.LOCALE', 'fr')
            translationsFile = file('messages_fr.xtb')
        }
    }
}
```

### WASM and Binaryen

With `backend = 'WASM'`, the plugin downloads [Binaryen](https://github.com/WebAssembly/binaryen) for the machine
(Linux, macOS, Windows; x86_64 or ARM) from its GitHub releases the first time a build needs it. It keeps it under
`~/.gradle/caches/j2cl/binaryen`, so each version is downloaded once. The archive's SHA-256 is checked against the
one pinned in the plugin, or for another version, the one the release publishes.

```groovy
j2cl {
    binaryenVersion = '125'                       // default 125, as the Maven plugin's CI
    binaryenDownloadUrl = 'https://mirror/binaryen' // a mirror with GitHub's layout
    wasmOpt = file('/usr/local/bin/wasm-opt')     // an installed wasm-opt: nothing is downloaded
}
```

WASM tests run in Chrome (`test { webdriver = 'chrome' }`): HtmlUnit can't run WebAssembly.

### Tests

`./gradlew check` (or `j2clTest`) compiles the classes annotated with `@J2clTestInput` under `src/test/java`
and runs them in HtmlUnit, like the Maven plugin's `test` goal. The J2CL JUnit artifacts (`junit-annotations`,
`junit-emul`, `gwttestcase-emul`) are added to `testCompileOnly`, so the tests compile without declaring them.
Each test class gets a JUnit XML report in `build/test-results/j2clTest`.

```groovy
j2cl {
    test {
        webdriver = 'chrome'      // default htmlunit; chrome needs Chrome installed
        timeout = 120             // seconds per test class, default 60
        checkAssertions = false   // default true
        compilationLevel = 'ADVANCED_OPTIMIZATIONS' // default SIMPLE_OPTIMIZATIONS
    }
}
```

`./gradlew check -Pj2cl.skipTests` (or `test { skipTests = true }`) compiles the tests and their pages without
running them, like Maven's `skipTests`; `-x j2clTest` skips them entirely.

The test sources of a J2CL application are J2CL tests, so the plugin skips Gradle's JVM `test` task. A project
with JVM tests as well can turn it back on with `tasks.named('test') { setOnlyIf { true } }`.

### Shared cache

Each project keeps its stages in its build directory. With `sharedCacheDir` set, the stages of jar dependencies
whose own dependencies are all jars (the libraries) are built once per machine instead, and every build and project
that uses the same folder reuses them:

```groovy
j2cl {
    sharedCacheDir = file("${gradle.gradleUserHomeDir}/j2cl-shared") // default: unset, no shared cache
    sharedCacheVerify = true   // check every file of an entry against its manifest on each use; default false
    sharedCacheMaxAgeDays = 30 // entries unused this long are deleted; default 30
}
```

Entries are immutable, named by a hash of the jar, the jars it compiles against and the settings, and published by
an atomic move, so concurrent builds need no locks. An entry with a missing or resized file is moved aside with a
warning and rebuilt. Entries live under a folder named for the plugin version, so a new version never reuses an
older one's entries.

### Watch

```sh
./gradlew j2clWatch --continuous
```

Recompiles on every change to the application or the projects it depends on, reusing the stages of everything
that didn't change. Source maps are on and, like the Maven plugin's `watch` goal, the compilation level can be
set apart from the release build:

```groovy
j2cl {
    watch {
        compilationLevel = 'BUNDLE_JAR' // default: j2cl.compilationLevel
        enableSourcemaps = true         // default true
    }
}
```

## Build

```sh
./gradlew build          # compile, unit tests, TestKit functional tests
./gradlew functionalTest # TestKit tests only
```

The plugin targets Java 21 bytecode (`--release 21`) and builds with any JDK 17+ that can run Gradle 9.

## Releasing

Releases go to Maven Central under `com.stackfloss.j2cl`, from the `Release` workflow. Pushing the tag is the
release: a version on Maven Central can never be removed or replaced, so a fix always needs a new version.

1. Set `version` in `gradle.properties` to the release version and merge it to `main`.
2. Tag the merge commit `v<version>` (e.g. `v0.1.1`) and push the tag. Only org and repository admins can push `v*`
   tags (tag ruleset "release tags").
3. The workflow checks that the tag matches `version` and is on `main`, and runs the full build.
4. Approve the **release** deployment on the workflow run's page (the `release` environment requires a reviewer).
   The workflow then signs the artifacts, uploads them, and releases them once Central has validated them. They
   appear on Maven Central within about half an hour.
5. It creates a GitHub release with notes generated from the PRs merged since the previous tag, grouped as in
   `.github/release.yml` (Renovate's dependency updates in a section of their own). Edit the notes on GitHub to add a
   summary, e.g. breaking changes.

The workflow reads four repository secrets: `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a Central Portal
user token) and `SIGNING_KEY` and `SIGNING_KEY_PASSWORD` (the ASCII-armored release signing key, fingerprint
`04152D6241FAF6C629137674032EBF7B23120BE8`, and its passphrase). `./gradlew publishToMavenLocal` builds the same
artifacts locally, unsigned, for checking.
