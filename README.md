# gradle-spectral-plugin

Runs the [Spectral](https://github.com/stoplightio/spectral) OpenAPI/AsyncAPI linter from Gradle.
Plugin id `io.github.gabeql.spectral`, task `spectralLint`, wired into `check`.

Inputs and outputs are declared, so an unchanged lint is `UP-TO-DATE` and a clean checkout is
`FROM-CACHE`. The pinned CLI version installs from npm under the Gradle user home, so builds don't
depend on whatever `spectral` is on `PATH`.

## Install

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

Or from a checkout: `pluginManagement { includeBuild("../gradle-spectral-plugin") }`.

## Usage

Needs `node`/`npm`; the CLI itself is installed by the plugin.

```kotlin
plugins { id("io.github.gabeql.spectral") }
spectral {
    // Required: documents to lint. Directories are expanded.
    inputSpecs.from(layout.projectDirectory.file("api/openapi.yaml"))
    // Optional: defaults to a generated ruleset extending `spectral:oas`.
    ruleset.set(layout.projectDirectory.file("spectral.yaml"))
    toolVersion.set("6.16.2")
    failOnError.set(true)       // default
    failSeverity.set("error")   // error | warn | info | hint
    reportFormat.set("json")
    registryUrl.set("https://npm.internal.example.com")  // npm mirror
    additionalArguments.set(listOf("--show-documentation-url"))
}
```

The report lands in `build/reports/spectral/report.json`.

## Notes

- The CLI installs once per machine under `~/.gradle/spectral-cli/` and survives `clean`.
- Only name and version are fingerprinted, so an npm mirror doesn't partition the build cache.
- `inputSpecs` matching nothing fails the build rather than skipping.
- `./gradlew build` runs the tests; `-Pspectral.allowNetwork=false` skips the network ones.

## License

MIT.
