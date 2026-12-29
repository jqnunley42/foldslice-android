package com.foldslice.cadscript

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean

class WebViewOpenScadCompilerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val unitCubeAsciiStl =
        """
        solid cube
          facet normal 0 0 -1
            outer loop
              vertex 0 0 0
              vertex 0 10 0
              vertex 10 10 0
            endloop
          endfacet
          facet normal 0 0 -1
            outer loop
              vertex 0 0 0
              vertex 10 10 0
              vertex 10 0 0
            endloop
          endfacet
          facet normal 0 0 1
            outer loop
              vertex 0 0 10
              vertex 10 10 10
              vertex 0 10 10
            endloop
          endfacet
          facet normal 0 0 1
            outer loop
              vertex 0 0 10
              vertex 10 0 10
              vertex 10 10 10
            endloop
          endfacet
        endsolid cube
        """.trimIndent()

    @Test
    fun blocksForbiddenDirectiveBeforeInvokingRunner() = runTest {
        val invoked = AtomicBoolean(false)
        val compiler =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    invoked.set(true)
                    OpenScadRawOutput(stlText = unitCubeAsciiStl, diagnosticLines = emptyList())
                },
            )

        val outFile = tempFolder.newFile("blocked.stl")
        val error =
            runCatching {
                compiler.compile("import(\"evil.stl\");", CadScriptLanguage.OPENSCAD, outFile)
            }.exceptionOrNull()

        assertTrue(error is CadScriptException.SecurityPolicyViolation)
        assertFalse(invoked.get())
    }

    @Test
    fun parsesValidStlComputesSourceHashAndPropagatesWarnings() = runTest {
        val compiler =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    OpenScadRawOutput(
                        stlText = unitCubeAsciiStl,
                        diagnosticLines = listOf("WARNING: Minor warning in file /input.scad, line 3"),
                    )
                },
            )

        val outFile = tempFolder.newFile("valid.stl")
        val result = compiler.compile("cube([10, 10, 10]);", CadScriptLanguage.OPENSCAD, outFile)
        assertEquals(4, result.triangleCount)
        assertEquals(10.0, result.bounds.sizeX, 1e-4)
        assertEquals(10.0, result.bounds.sizeY, 1e-4)
        assertEquals(10.0, result.bounds.sizeZ, 1e-4)
        assertEquals(1, result.warnings.size)
        assertEquals(64, result.sourceHash.length)
        assertTrue(outFile.exists())
        assertTrue(outFile.length() > 0L)
    }

    @Test
    fun enforcesCompileTimeout() = runTest {
        val compiler =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    delay(5_000L)
                    OpenScadRawOutput(stlText = unitCubeAsciiStl, diagnosticLines = emptyList())
                },
                timeoutMs = 50L,
            )

        val outFile = tempFolder.newFile("timeout.stl")
        val error =
            runCatching {
                compiler.compile("cube([10, 10, 10]);", CadScriptLanguage.OPENSCAD, outFile)
            }.exceptionOrNull()

        assertTrue(error is CadScriptException.CompileTimeout)
    }

    @Test
    fun enforcesOutputByteCapBothFromRunnerFlagAndPayloadSize() = runTest {
        val cappedByFlag =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    OpenScadRawOutput(stlText = null, diagnosticLines = emptyList(), outputBytesExceeded = 60L * 1024L * 1024L)
                },
            )
        val flagError =
            runCatching {
                cappedByFlag.compile("cube(10);", CadScriptLanguage.OPENSCAD, tempFolder.newFile("cap1.stl"))
            }.exceptionOrNull()
        assertTrue(flagError is CadScriptException.OutputLimitExceeded)

        val cappedBySize =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    OpenScadRawOutput(stlText = unitCubeAsciiStl, diagnosticLines = emptyList())
                },
                maxOutputBytes = 64L,
            )
        val sizeError =
            runCatching {
                cappedBySize.compile("cube(10);", CadScriptLanguage.OPENSCAD, tempFolder.newFile("cap2.stl"))
            }.exceptionOrNull()
        assertTrue(sizeError is CadScriptException.OutputLimitExceeded)
    }

    @Test
    fun surfacesParsedDiagnosticsOnCompileFailure() = runTest {
        val compiler =
            WebViewOpenScadCompiler(
                runner = { _, _, _ ->
                    OpenScadRawOutput(
                        stlText = null,
                        diagnosticLines = listOf("ERROR: Parser error: syntax error in file /input.scad, line 4"),
                        failureMessage = "syntax failure",
                    )
                },
            )

        val error =
            runCatching {
                compiler.compile("cube([10, 10, 10]", CadScriptLanguage.OPENSCAD, tempFolder.newFile("err.stl"))
            }.exceptionOrNull()

        assertTrue(error is CadScriptException.CompileFailed)
        val failed = error as CadScriptException.CompileFailed
        assertEquals(1, failed.diagnostics.size)
        assertEquals(4, failed.diagnostics[0].line)
        assertTrue(failed.diagnostics[0].isError)
    }

    @Test
    fun sandboxUrlPolicyAllowsOnlyBundledRunnerAndOpenScadModule() {
        assertNotNull(OpenScadSandboxPolicy.resolveAllowedAsset("https://openscad.foldslice.internal/runner.html"))
        assertNotNull(OpenScadSandboxPolicy.resolveAllowedAsset("https://openscad.foldslice.internal/openscad.js"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("https://openscad.foldslice.internal/runner.html?x=1"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("https://openscad.foldslice.internal/other.js"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("http://openscad.foldslice.internal/runner.html"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("https://example.com/openscad.js"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("file:///etc/passwd"))
        assertFalse(OpenScadSandboxPolicy.isAllowedUrl("https://openscad.foldslice.internal:8443/runner.html"))
    }
}
