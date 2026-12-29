package com.foldslice.slicercore.parser

import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MeshParserTest {
    @Test
    fun `parses binary STL including binary header starting with solid`() {
        val cube = DemoMeshes.calibrationCube20mm()
        val normalBinary = encodeBinaryStl(cube, header = "FoldSlice Binary Export")
        val parsed = MeshImportService.parse("cube.stl", { ByteArrayInputStream(normalBinary) }, normalBinary.size.toLong())
        assertEquals(1, parsed.size)
        assertEquals(12, parsed[0].triangleCount)
        assertEquals(20.0, parsed[0].bounds.sizeX, 1e-4)

        val trickyBinary = encodeBinaryStl(cube, header = "solid looks_like_ascii_but_is_binary")
        val parsedWithSize =
            MeshImportService.parse("tricky.stl", { ByteArrayInputStream(trickyBinary) }, trickyBinary.size.toLong())
        assertEquals(1, parsedWithSize.size)
        assertEquals(12, parsedWithSize[0].triangleCount)

        val parsedWithoutSize = MeshImportService.parse("tricky_nosize.stl", { ByteArrayInputStream(trickyBinary) })
        assertEquals(1, parsedWithoutSize.size)
        assertEquals(12, parsedWithoutSize[0].triangleCount)
    }

    @Test
    fun `parses ASCII STL and rejects truncated binary and ASCII STL`() {
        val ascii =
            """
            solid test_tri
              facet normal 0 0 1
                outer loop
                  vertex 0 0 0
                  vertex 10 0 0
                  vertex 0 10 0
                endloop
              endfacet
            endsolid test_tri
            """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = MeshImportService.parse("tri.stl", { ByteArrayInputStream(ascii) }, ascii.size.toLong())
        assertEquals(1, parsed.size)
        assertEquals("test_tri", parsed[0].name)
        assertEquals(1, parsed[0].triangleCount)

        val fullBinary = encodeBinaryStl(DemoMeshes.calibrationCube20mm(), header = "bin")
        val truncatedBinary = fullBinary.copyOf(fullBinary.size - 20)
        assertThrows<SlicerException.MalformedFormat> {
            MeshImportService.parse("broken.stl", { ByteArrayInputStream(truncatedBinary) }, truncatedBinary.size.toLong())
        }

        val truncatedAscii = "solid broken\n  facet normal 0 0 1\n    outer loop\n      vertex 0 0 0".toByteArray(Charsets.UTF_8)
        assertThrows<SlicerException.MalformedFormat> {
            MeshImportService.parse("broken_ascii.stl", { ByteArrayInputStream(truncatedAscii) })
        }
    }

    @Test
    fun `parses OBJ with quad fan triangulation texture normal slashes and negative indices`() {
        val obj =
            """
            # Sample quad + triangle OBJ
            o PlatePart
            v 0 0 0
            v 10 0 0
            v 10 10 0
            v 0 10 0
            v 5 5 10
            vt 0 0
            vn 0 0 1
            f 1/1/1 2/1/1 3/1/1 4/1/1
            f -5//1 -4//1 -1//1
            """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = MeshImportService.parse("part.obj", { ByteArrayInputStream(obj) })
        assertEquals(1, parsed.size)
        assertEquals("PlatePart", parsed[0].name)
        // Quad -> 2 triangles + 1 triangle = 3 triangles.
        assertEquals(3, parsed[0].triangleCount)
        assertEquals(10.0, parsed[0].bounds.max.z, 1e-6)
    }

    @Test
    fun `parses 3MF with unit conversion build item transform and sub-model component reference`() {
        val subModelXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <model unit="centimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
              <resources>
                <object id="10" name="SubTri" type="model">
                  <mesh>
                    <vertices>
                      <vertex x="0" y="0" z="0"/>
                      <vertex x="1" y="0" z="0"/>
                      <vertex x="0" y="2" z="0"/>
                    </vertices>
                    <triangles>
                      <triangle v1="0" v2="1" v3="2"/>
                    </triangles>
                  </mesh>
                </object>
              </resources>
            </model>
            """.trimIndent()

        val rootModelXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <model unit="millimeter"
                   xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02"
                   xmlns:p="http://schemas.microsoft.com/3dmanufacturing/production/2015/06">
              <resources>
                <object id="2" name="AssemblyPart" type="model">
                  <components>
                    <component p:path="/3D/Objects/part.model" objectid="10" transform="1 0 0 0 1 0 0 0 1 5 0 3"/>
                  </components>
                </object>
              </resources>
              <build>
                <item objectid="2" transform="1 0 0 0 1 0 0 0 1 10 20 0"/>
              </build>
            </model>
            """.trimIndent()

        val archiveBytes =
            buildZip(
                mapOf(
                    "3D/3dmodel.model" to rootModelXml.toByteArray(Charsets.UTF_8),
                    "3D/Objects/part.model" to subModelXml.toByteArray(Charsets.UTF_8),
                ),
            )

        val meshes = MeshImportService.parse("assembly.3mf", { ByteArrayInputStream(archiveBytes) }, archiveBytes.size.toLong())
        assertEquals(1, meshes.size)
        assertEquals("AssemblyPart", meshes[0].name)
        assertEquals(1, meshes[0].triangleCount)
        val b = meshes[0].bounds
        // SubTri in cm: x=[0..10mm], y=[0..20mm], translated by (5,0,3) then (10,20,0) -> x=[15..25], y=[20..40], z=3
        assertEquals(15.0, b.min.x, 1e-4)
        assertEquals(25.0, b.max.x, 1e-4)
        assertEquals(20.0, b.min.y, 1e-4)
        assertEquals(40.0, b.max.y, 1e-4)
        assertEquals(3.0, b.min.z, 1e-4)
    }

    @Test
    fun `enforces size cap triangle cap NaN Inf coordinate cap and degenerate filtering`() {
        assertThrows<SlicerException.FileTooLarge> {
            MeshImportService.parse(
                fileName = "huge.stl",
                inputProvider = { ByteArrayInputStream(ByteArray(0)) },
                declaredSizeBytes = SlicerLimits.MAX_INPUT_BYTES + 1L,
            )
        }

        // Binary STL header claiming > 500,000 triangles
        val header = ByteBuffer.allocate(84).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(80, SlicerLimits.MAX_TRIANGLES + 1)
        assertThrows<SlicerException.TriangleLimitExceeded> {
            MeshImportService.parse("too_many.stl", { ByteArrayInputStream(header.array()) })
        }

        // Non-finite & out-of-range coordinates
        val nanObj = "v NaN 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".toByteArray(Charsets.UTF_8)
        assertThrows<SlicerException.InvalidGeometry> {
            MeshImportService.parse("nan.obj", { ByteArrayInputStream(nanObj) })
        }

        val infObj = "v Infinity 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".toByteArray(Charsets.UTF_8)
        assertThrows<SlicerException.InvalidGeometry> {
            MeshImportService.parse("inf.obj", { ByteArrayInputStream(infObj) })
        }

        val hugeCoordObj = "v 10001 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".toByteArray(Charsets.UTF_8)
        assertThrows<SlicerException.InvalidGeometry> {
            MeshImportService.parse("far.obj", { ByteArrayInputStream(hugeCoordObj) })
        }

        // Degenerate zero-area triangle filtered out while keeping valid triangle
        val withDegenerate =
            """
            v 0 0 0
            v 1 0 0
            v 2 0 0
            v 0 5 0
            f 1 2 3
            f 1 2 4
            """.trimIndent().toByteArray(Charsets.UTF_8)
        val parsed = MeshImportService.parse("degen.obj", { ByteArrayInputStream(withDegenerate) })
        assertEquals(1, parsed[0].triangleCount)

        // Unsupported extension
        assertThrows<SlicerException.MalformedFormat> {
            MeshImportService.parse("model.step", { ByteArrayInputStream(ByteArray(0)) })
        }

        // Streaming byte cap enforced even when declaredSizeBytes is null
        val infiniteStream =
            object : InputStream() {
                override fun read(): Int = ' '.code

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    b.fill(' '.code.toByte(), off, off + len)
                    return len
                }
            }
        assertThrows<SlicerException.FileTooLarge> {
            MeshImportService.parse("stream_bomb.obj", { infiniteStream })
        }
    }

    @Test
    fun `rejects 3MF zip bomb path traversal and XXE payloads`() {
        val bombBytes = buildZip(mapOf("3D/3dmodel.model" to ByteArray(512_000) { 'A'.code.toByte() }), level = Deflater.BEST_COMPRESSION)
        assertThrows<SlicerException.ZipBombDetected> {
            MeshImportService.parse("bomb.3mf", { ByteArrayInputStream(bombBytes) })
        }

        val traversalNames = listOf("../evil.model", "3D/../../evil.model", "/abs.model", "3D\\evil.model", "bad\u0000.model")
        for (badName in traversalNames) {
            val badZip = buildZip(mapOf(badName to "<model/>".toByteArray(Charsets.UTF_8)))
            assertThrows<SlicerException.ZipPathTraversal> {
                MeshImportService.parse("trav.3mf", { ByteArrayInputStream(badZip) })
            }
        }

        val xxeXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <model xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">
              <resources><object id="1" name="&xxe;"><mesh><vertices/><triangles/></mesh></object></resources>
            </model>
            """.trimIndent().toByteArray(Charsets.UTF_8)
        val xxeZip = buildZip(mapOf("3D/3dmodel.model" to xxeXml))
        assertThrows<SlicerException.MalformedFormat> {
            MeshImportService.parse("xxe.3mf", { ByteArrayInputStream(xxeZip) })
        }
    }

    private fun encodeBinaryStl(
        mesh: com.foldslice.slicercore.model.Mesh3D,
        header: String,
    ): ByteArray {
        val out = ByteBuffer.allocate(84 + 50 * mesh.triangleCount).order(ByteOrder.LITTLE_ENDIAN)
        val headerBytes = header.toByteArray(Charsets.US_ASCII)
        out.put(headerBytes, 0, minOf(headerBytes.size, 80))
        out.position(80)
        out.putInt(mesh.triangleCount)
        for (tri in mesh.triangles) {
            out.putFloat(tri.unitNormal.x.toFloat())
            out.putFloat(tri.unitNormal.y.toFloat())
            out.putFloat(tri.unitNormal.z.toFloat())
            for (v in listOf(tri.v0, tri.v1, tri.v2)) {
                out.putFloat(v.x.toFloat())
                out.putFloat(v.y.toFloat())
                out.putFloat(v.z.toFloat())
            }
            out.putShort(0)
        }
        return out.array()
    }

    private fun buildZip(
        entries: Map<String, ByteArray>,
        level: Int = Deflater.DEFAULT_COMPRESSION,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.setLevel(level)
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName} to be thrown")
        } catch (ex: Throwable) {
            assertTrue("Expected ${T::class.java.simpleName}, got ${ex::class.java.name}: ${ex.message}", ex is T)
        }
    }
}
