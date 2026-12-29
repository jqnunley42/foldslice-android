package com.foldslice.cadscript

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.Vec3
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.round

class OpenScadWasmNodeIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun compilesParametricCsgWithBundledOpenScadWasmAndValidatesWatertightBounds() = runTest {
        val openScadJs = resolveOpenScadJsAsset()
        val scadScript =
            "difference() { cube([20,20,10], center=true); cylinder(h=14, r=5, center=true, \$fn=24); }"
        val stlOutputFile = tempFolder.newFile("compiled_node.stl")
        val runnerMjs = tempFolder.newFile("run_openscad.mjs")
        val outputPath = tempFolder.newFile("raw_output.stl")

        runnerMjs.writeText(
            """
            import { writeFileSync } from "node:fs";
            import { pathToFileURL } from "node:url";

            const jsPath = process.argv[2];
            const outPath = process.argv[3];
            const code = process.argv[4];

            const { createOpenSCAD } = await import(pathToFileURL(jsPath).href);
            const logs = [];
            const scad = await createOpenSCAD({
              print: (line) => logs.push(String(line)),
              printErr: (line) => logs.push(String(line)),
            });
            const stl = await scad.renderToStl(code);
            writeFileSync(outPath, stl, "utf8");
            process.stdout.write(JSON.stringify(logs));
            """.trimIndent(),
            Charsets.UTF_8,
        )

        val compiler =
            WebViewOpenScadCompiler(
                runner = { source, timeoutMs, _ ->
                    val process =
                        ProcessBuilder(
                            "node",
                            runnerMjs.absolutePath,
                            openScadJs.absolutePath,
                            outputPath.absolutePath,
                            source,
                        ).redirectErrorStream(false).start()
                    val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                    if (!finished) {
                        process.destroyForcibly()
                        return@WebViewOpenScadCompiler OpenScadRawOutput(
                            stlText = null,
                            diagnosticLines = listOf("ERROR: node openscad-wasm execution timed out"),
                            failureMessage = "Timed out",
                        )
                    }
                    val exitCode = process.exitValue()
                    val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
                    val stderr = process.errorStream.bufferedReader(Charsets.UTF_8).readText()
                    if (exitCode != 0) {
                        OpenScadRawOutput(
                            stlText = null,
                            diagnosticLines = stderr.lines() + stdout.lines(),
                            failureMessage = "node exited with code $exitCode: $stderr",
                        )
                    } else {
                        OpenScadRawOutput(
                            stlText = outputPath.readText(Charsets.UTF_8),
                            diagnosticLines = listOf(stdout),
                        )
                    }
                },
            )

        val result = compiler.compile(scadScript, CadScriptLanguage.OPENSCAD, stlOutputFile)
        assertTrue("Expected positive triangle count", result.triangleCount > 0)
        assertEquals(20.0, result.bounds.sizeX, 0.01)
        assertEquals(20.0, result.bounds.sizeY, 0.01)
        assertEquals(10.0, result.bounds.sizeZ, 0.01)
        assertEquals(-10.0, result.bounds.min.x, 0.01)
        assertEquals(10.0, result.bounds.max.x, 0.01)
        assertEquals(-10.0, result.bounds.min.y, 0.01)
        assertEquals(10.0, result.bounds.max.y, 0.01)
        assertEquals(-5.0, result.bounds.min.z, 0.01)
        assertEquals(5.0, result.bounds.max.z, 0.01)

        val combinedMesh = Mesh3D(name = "compiled", triangles = result.meshes.flatMap { it.triangles })
        assertWatertight(combinedMesh)

        val volume = computeSignedVolume(combinedMesh)
        val expectedVolume = (20.0 * 20.0 * 10.0) - (PI * 5.0 * 5.0 * 10.0)
        assertTrue("Expected positive volume ~$expectedVolume, got $volume", abs(volume - expectedVolume) < 120.0)
    }

    private fun resolveOpenScadJsAsset(): File {
        val candidates =
            listOf(
                File("src/main/assets/openscad/openscad.js"),
                File("cad-script/src/main/assets/openscad/openscad.js"),
            )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate bundled openscad.js asset from cwd=${File(".").absolutePath}")
    }

    private fun assertWatertight(mesh: Mesh3D) {
        val directedCounts = mutableMapOf<Pair<QuantizedVertex, QuantizedVertex>, Int>()
        for (tri in mesh.triangles) {
            val a = quantize(tri.v0)
            val b = quantize(tri.v1)
            val c = quantize(tri.v2)
            recordDirectedEdge(directedCounts, a, b)
            recordDirectedEdge(directedCounts, b, c)
            recordDirectedEdge(directedCounts, c, a)
        }
        assertTrue("Mesh has ${directedCounts.size} unpaired directed half-edges", directedCounts.isEmpty())
    }

    private fun recordDirectedEdge(
        map: MutableMap<Pair<QuantizedVertex, QuantizedVertex>, Int>,
        from: QuantizedVertex,
        to: QuantizedVertex,
    ) {
        val reverse = to to from
        val revCount = map[reverse]
        if (revCount != null && revCount > 0) {
            if (revCount == 1) map.remove(reverse) else map[reverse] = revCount - 1
        } else {
            val forward = from to to
            map[forward] = (map[forward] ?: 0) + 1
        }
    }

    private fun computeSignedVolume(mesh: Mesh3D): Double {
        var sum = 0.0
        for (tri in mesh.triangles) {
            sum += tri.v0.dot(tri.v1.cross(tri.v2)) / 6.0
        }
        return abs(sum)
    }

    private fun quantize(v: Vec3): QuantizedVertex = QuantizedVertex(
        x = round(v.x * 10_000.0).toLong(),
        y = round(v.y * 10_000.0).toLong(),
        z = round(v.z * 10_000.0).toLong(),
    )

    private data class QuantizedVertex(val x: Long, val y: Long, val z: Long)
}
