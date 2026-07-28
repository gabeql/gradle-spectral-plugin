package io.github.gabeql.spectral

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Verifies the Spectral plugin against a real Gradle build.
 *
 * Tests that need to install the CLI from npm are skipped when the sandbox blocks egress; the wiring
 * assertions (plugin applies, task exists, `check` depends on it, the default ruleset is generated)
 * always run because they need no network at all.
 */
class SpectralPluginFunctionalTest {

    @TempDir
    lateinit var projectDir: File

    private val networkAllowed: Boolean
        get() = System.getProperty("spectral.allowNetwork", "true").toBoolean()

    private fun runner(vararg arguments: String): GradleRunner = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")
        .forwardOutput()

    private fun writeProject(specBody: String = VALID_SPEC, extraConfig: String = "") {
        // A local build cache inside the test's own directory, so cache-reuse assertions survive
        // deleting `build/` without leaking state between tests.
        val cacheDir = projectDir.resolve("local-build-cache").invariantSeparatorsPath
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            rootProject.name = "sample"
            buildCache {
                local {
                    directory = "$cacheDir"
                }
            }
            """.trimIndent() + "\n",
        )
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("io.github.gabeql.spectral")
            }

            spectral {
                inputSpecs.from("openapi.yaml")
            }
            $extraConfig
            """.trimIndent() + "\n",
        )
        projectDir.resolve("openapi.yaml").writeText(specBody)
    }

    @Test
    fun `task is registered and wired into check`() {
        writeProject()

        val result = runner("tasks", "--all").build()

        assertTrue(
            result.output.contains("spectralLint"),
            "Expected spectralLint to be listed among the project's tasks.",
        )

        // `check` must reach the lint task; dry-run shows the resolved task graph without executing.
        val dryRun = runner("check", "--dry-run").build()
        assertTrue(
            dryRun.output.contains(":spectralLint SKIPPED"),
            "Expected `check` to depend on spectralLint. Output:\n${dryRun.output}",
        )
    }

    @Test
    fun `generates a default ruleset extending spectral oas when none is configured`() {
        // Spectral has no implicit default: invoked without `--ruleset` it exits without linting
        // anything, so a zero-configuration build would silently verify nothing.
        writeProject()

        runner("spectralDefaultRuleset").build()

        val generated = projectDir.resolve("build/spectral/default-ruleset.yaml")
        assertTrue(generated.isFile, "Expected a generated default ruleset.")
        assertTrue(
            generated.readText().contains("""extends: ["spectral:oas"]"""),
            "The generated ruleset must extend spectral:oas. Got:\n${generated.readText()}",
        )
    }

    @Test
    fun `a configured ruleset takes precedence over the generated default`() {
        writeProject(
            extraConfig = """
                spectral {
                    ruleset.set(layout.projectDirectory.file("my-rules.yaml"))
                }
            """.trimIndent(),
        )
        projectDir.resolve("my-rules.yaml").writeText("""extends: ["spectral:oas"]""" + "\n")

        val result = runner("spectralLint", "--dry-run").build()
        assertTrue(
            !result.output.contains(":spectralDefaultRuleset"),
            "A user-supplied ruleset must not drag in the generator. Output:\n${result.output}",
        )
    }

    @Test
    fun `fails loudly when configured spec paths match nothing`() {
        // A mistyped path is the classic way to misconfigure a linter. Skipping quietly would leave
        // `check` green while verifying nothing at all, which is strictly worse than failing.
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("io.github.gabeql.spectral")
            }

            spectral {
                inputSpecs.from("does-not-exist.yaml")
            }
            """.trimIndent() + "\n",
        )

        val result = runner("spectralLint").buildAndFail()
        assertTrue(
            result.output.contains("nothing was linted"),
            "Expected an explicit failure for unmatched spec paths. Output:\n${result.output}",
        )
    }

    @Test
    fun `applying the plugin without configuring specs stays painless`() {
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("io.github.gabeql.spectral")
            }
            """.trimIndent() + "\n",
        )

        val result = runner("spectralLint").build()
        assertTrue(
            result.output.contains("nothing to lint") ||
                result.task(":spectralLint")?.outcome == TaskOutcome.NO_SOURCE,
            "Applying the plugin with no specs must not fail. Output:\n${result.output}",
        )
    }

    @Test
    fun `lints a valid spec and is up-to-date on re-run`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject()

        val first = runner("spectralLint").build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":spectralLint")?.outcome)

        val report = projectDir.resolve("build/reports/spectral/report.json")
        assertTrue(report.isFile, "Expected the declared report output to exist.")

        // The core promise over a raw Exec task: unchanged inputs mean no work at all.
        val second = runner("spectralLint").build()
        assertEquals(
            TaskOutcome.UP_TO_DATE,
            second.task(":spectralLint")?.outcome,
            "Re-running with unchanged inputs must be UP-TO-DATE.",
        )
    }

    @Test
    fun `results are served from the build cache after the outputs are deleted`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject()

        runner("spectralLint", "--build-cache").build()
        projectDir.resolve("build").deleteRecursively()

        // Nothing an `Exec` task can do: a wiped output directory still costs no work.
        val cached = runner("spectralLint", "--build-cache").build()
        assertEquals(
            TaskOutcome.FROM_CACHE,
            cached.task(":spectralLint")?.outcome,
            "Expected the lint result to come from the build cache.",
        )
    }

    @Test
    fun `registry mirrors do not partition the build cache`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject()
        runner("spectralLint", "--build-cache").build()
        projectDir.resolve("build").deleteRecursively()

        // Where the package is fetched from is site-specific; it changes which registry serves the
        // bytes, not what the lint concludes. Pointing at a mirror must therefore still hit the
        // cache, otherwise CI and developer machines could never share results.
        writeProject(
            extraConfig = """
                spectral {
                    registryUrl.set("https://registry.npmjs.org/")
                }
            """.trimIndent(),
        )

        val cached = runner("spectralLint", "--build-cache").build()
        assertEquals(
            TaskOutcome.FROM_CACHE,
            cached.task(":spectralLint")?.outcome,
            "Changing only the npm registry must not invalidate cached results.",
        )
    }

    @Test
    fun `accepts a directory as the spec source`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        // `from("api")` is a natural thing to write. Discarding directories would lint nothing while
        // still reporting success, and would skip writing the declared output.
        writeProject()
        projectDir.resolve("api").mkdirs()
        projectDir.resolve("api/openapi.yaml").writeText(VALID_SPEC)
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("io.github.gabeql.spectral")
            }

            spectral {
                inputSpecs.from("api")
            }
            """.trimIndent() + "\n",
        )

        val result = runner("spectralLint").build()
        assertTrue(
            result.output.contains("found no violations in 1 file(s)"),
            "Expected the directory's contents to be linted. Output:\n${result.output}",
        )
        assertTrue(
            projectDir.resolve("build/reports/spectral/report.json").isFile,
            "The declared report output must exist even for directory inputs.",
        )
    }

    @Test
    fun `changing the spec invalidates the previous result`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject()

        runner("spectralLint").build()
        projectDir.resolve("openapi.yaml").writeText(
            VALID_SPEC.replace("Sample API", "Renamed API"),
        )

        val rerun = runner("spectralLint").build()
        assertEquals(
            TaskOutcome.SUCCESS,
            rerun.task(":spectralLint")?.outcome,
            "Editing the spec must re-run the lint.",
        )
    }

    @Test
    fun `fails the build when the spec violates the ruleset`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject(specBody = INVALID_SPEC)

        val result = runner("spectralLint").buildAndFail()
        assertTrue(
            result.output.contains("Spectral reported violations"),
            "Expected a lint failure message. Output:\n${result.output}",
        )
    }

    @Test
    fun `failOnError false reports violations without failing`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject(
            specBody = INVALID_SPEC,
            extraConfig = """
                spectral {
                    failOnError.set(false)
                }
            """.trimIndent(),
        )

        val result = runner("spectralLint").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":spectralLint")?.outcome)
        assertTrue(
            result.output.contains("failOnError is disabled"),
            "Expected a warning instead of a failure. Output:\n${result.output}",
        )
    }

    @Test
    fun `supports the configuration cache`() {
        assumeTrue(networkAllowed, "Requires network access to install the Spectral CLI from npm.")
        writeProject()

        runner("spectralLint", "--configuration-cache").build()
        val second = runner("spectralLint", "--configuration-cache").build()

        assertTrue(
            second.output.contains("Reusing configuration cache") ||
                second.output.contains("Configuration cache entry reused"),
            "Expected the configuration cache to be reused. Output:\n${second.output}",
        )
    }

    private companion object {
        // Passes `spectral:oas` cleanly: has servers, contact, description, and a documented path.
        val VALID_SPEC = """
            openapi: 3.0.3
            info:
              title: Sample API
              version: 1.0.0
              description: A tiny spec used to exercise the plugin.
              contact:
                name: API Team
                url: https://example.com/support
                email: api@example.com
              license:
                name: MIT
                url: https://opensource.org/licenses/MIT
            servers:
              - url: https://api.example.com
                description: Production
            tags:
              - name: health
                description: Service health endpoints.
            paths:
              /health:
                get:
                  summary: Report service health.
                  description: Returns a simple liveness indicator.
                  operationId: getHealth
                  tags:
                    - health
                  responses:
                    '200':
                      description: The service is healthy.
                      content:
                        application/json:
                          schema:
                            type: object
                            properties:
                              status:
                                type: string
        """.trimIndent() + "\n"

        // Missing `info.version`, servers, and response descriptions: guaranteed error-severity hits.
        val INVALID_SPEC = """
            openapi: 3.0.3
            info:
              title: Broken API
            paths:
              /thing:
                get:
                  responses:
                    '200': {}
        """.trimIndent() + "\n"
    }
}
