# gradle-spectral-plugin

Runs the [Spectral](https://github.com/stoplightio/spectral) OpenAPI/AsyncAPI linter as a real,
cacheable Gradle task. Plugin id `io.github.gabeql.spectral`, task `spectralLint`, wired
into `check`.

The usual alternative — `tasks.register<Exec>("lintApi") { commandLine("spectral", "lint", ...) }` —
declares no inputs or outputs, so it re-runs on every build and can never be cached, and it resolves
`spectral` against `PATH`: CI pins one version in a Dockerfile, a developer has another from
`npm install -g`, and the build passes in one place and fails in the other. This plugin declares
specs, ruleset, tool version and CLI flags as inputs and the report as an output, so an unchanged
lint is `UP-TO-DATE` and a clean checkout is `FROM-CACHE`. It installs a pinned CLI from npm into a
private prefix under the Gradle user home and **never** falls back to a system-installed binary: if
the pinned CLI cannot be acquired the build fails with an actionable message.

## Install

Not on the Gradle Plugin Portal yet; portal publication is pending. Resolve it from GitHub Packages:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        maven {
            url = uri("https://maven.pkg.github.com/gabeql/gradle-spectral-plugin")
            credentials {  // GitHub Packages requires auth even for public artifacts
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
        gradlePluginPortal()
    }
    plugins { id("io.github.gabeql.spectral") version "0.1.0" }
}
```

Or from a checkout, with no credentials: `pluginManagement { includeBuild("../gradle-spectral-plugin") }`.

## Usage

Needs a working `node`/`npm`; the CLI itself is installed by the plugin.

```kotlin
plugins { id("io.github.gabeql.spectral") }
spectral {
    // Required: documents to lint. Directories are expanded.
    inputSpecs.from(layout.projectDirectory.file("api/openapi.yaml"))
    // Optional. When omitted the plugin generates a ruleset extending `spectral:oas`, because
    // Spectral has no implicit default and exits without linting if given none.
    ruleset.set(layout.projectDirectory.file("spectral.yaml"))
    toolVersion.set("6.16.2")   // pinned CLI version
    failOnError.set(true)       // fail the build on findings (default)
    failSeverity.set("error")   // error | warn | info | hint
    reportFormat.set("json")    // format of the generated report file
    registryUrl.set("https://npm.internal.example.com")  // optional npm mirror
    additionalArguments.set(listOf("--show-documentation-url"))
}
```

The report lands in `build/reports/spectral/report.json`. Pointing `inputSpecs` at paths that match
nothing is a build failure, not a silent skip.

## Caching and pinning

The CLI installs once per machine under `~/.gradle/spectral-cli/` and survives `clean`. An in-process
lock plus a file lock guard acquisition, and installs land atomically via a staging directory, so
parallel tasks and concurrent builds can neither corrupt an entry nor see a half-installed prefix.
Only name and version are fingerprinted as task inputs — the npm registry is `@Internal`, so a mirror
does not partition the build cache and a report from CI is reusable on another OS. `--offline`
succeeds when the cache is warm and fails clearly when it is not.

## Building

`./gradlew build` runs unit and TestKit tests; `-Pspectral.allowNetwork=false` skips network ones.

## License

MIT.
