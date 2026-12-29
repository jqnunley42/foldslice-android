package com.foldslice.cadscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CadMarkdownExtractorTest {
    @Test
    fun extractsLargestFencedOpenScadBlockAndPreservesHeaderComments() {
        val reply =
            """
            Here is a quick snippet first:
            ```scad
            cube([10, 10, 10]);
            ```

            And here is the complete parametric version:
              ```openscad
            // Parametric spacer ring
            /* [Dimensions] */
            outer_dia = 40; // [20:1:80]
            inner_dia = 24; // [10:1:60]
            height = 12; // [4:1:40]

            difference() {
                cylinder(h = height, d = outer_dia, ${'$'}fn = 48);
                translate([0, 0, -1]) cylinder(h = height + 2, d = inner_dia, ${'$'}fn = 48);
            }
            ```
            """.trimIndent()

        val extracted = CadMarkdownExtractor.extract(reply)
        assertNotNull(extracted)
        extracted!!
        assertEquals(CadScriptLanguage.OPENSCAD, extracted.language)
        assertTrue(extracted.extractedFromMarkdown)
        assertTrue(extracted.source.startsWith("// Parametric spacer ring"))
        assertTrue(extracted.source.contains("/* [Dimensions] */"))
        assertTrue(extracted.source.contains("difference()"))
    }

    @Test
    fun extractsFreeCadPythonBlockWithCrlfAndTags() {
        val reply =
            "Here is the FreeCAD script:\r\n" +
                "```python\r\n" +
                "import FreeCAD\r\n" +
                "import Part\r\n" +
                "doc = FreeCAD.newDocument(\"Box\")\r\n" +
                "box = Part.makeBox(20, 15, 10)\r\n" +
                "```\r\n"

        val extracted = CadMarkdownExtractor.extract(reply)
        assertNotNull(extracted)
        extracted!!
        assertEquals(CadScriptLanguage.FREECAD_PYTHON, extracted.language)
        assertTrue(extracted.extractedFromMarkdown)
        assertFalse(extracted.source.contains("\r"))
        assertTrue(extracted.source.contains("Part.makeBox(20, 15, 10)"))
    }

    @Test
    fun supportsFreecadAndPyFenceTagsAndLargestBlockWinsAcrossLanguages() {
        val reply =
            """
            ```py
            import Part
            b = Part.makeBox(10, 10, 10)
            ```
            ```freecad
            import FreeCAD
            import Part
            doc = FreeCAD.newDocument("Enclosure")
            outer = Part.makeBox(60, 40, 25)
            inner = Part.makeBox(54, 34, 22, FreeCAD.Vector(3, 3, 3))
            shape = outer.cut(inner)
            ```
            """.trimIndent()

        val extracted = CadMarkdownExtractor.extract(reply)
        assertNotNull(extracted)
        extracted!!
        assertEquals(CadScriptLanguage.FREECAD_PYTHON, extracted.language)
        assertTrue(extracted.source.contains("outer.cut(inner)"))
    }

    @Test
    fun detectsRawOpenScadAndRawFreeCadWithoutMarkdownFences() {
        val rawScad = "\$fn = 32;\r\ndifference() {\r\n    cube([20, 20, 10], center = true);\r\n    sphere(r = 6);\r\n}"
        val scadResult = CadMarkdownExtractor.extract(rawScad)
        assertNotNull(scadResult)
        scadResult!!
        assertEquals(CadScriptLanguage.OPENSCAD, scadResult.language)
        assertFalse(scadResult.extractedFromMarkdown)
        assertFalse(scadResult.source.contains("\r"))

        val rawPy = "import FreeCAD\nimport Part\nshape = Part.makeCylinder(8, 25)"
        val pyResult = CadMarkdownExtractor.extract(rawPy)
        assertNotNull(pyResult)
        pyResult!!
        assertEquals(CadScriptLanguage.FREECAD_PYTHON, pyResult.language)
        assertFalse(pyResult.extractedFromMarkdown)
    }

    @Test
    fun ignoresUnrelatedFencedBlocksAndPlainProse() {
        assertNull(CadMarkdownExtractor.extract("Sure! Tell me the wall thickness you want."))
        assertNull(CadMarkdownExtractor.extract("```json\n{\"width\": 20}\n```"))
        assertNull(CadMarkdownExtractor.extract("   \r\n\t  "))
    }

    @Test
    fun formatsCopyErrorForGeminiPromptWithDiagnosticsAndSafeFence() {
        val source = "// note with ``` triple ticks\ncube([10, 10, 10]"
        val diagnostics =
            listOf(
                CadDiagnostic(line = 2, column = 18, isError = true, message = "syntax error"),
                CadDiagnostic(line = 1, column = null, isError = false, message = "deprecated modifier"),
            )

        val prompt = CadMarkdownExtractor.formatErrorPromptForGemini(CadScriptLanguage.OPENSCAD, source, diagnostics)
        assertTrue(prompt.contains("OpenSCAD"))
        assertTrue(prompt.contains("[ERROR] (line 2, col 18) syntax error"))
        assertTrue(prompt.contains("[WARNING] (line 1) deprecated modifier"))
        assertTrue(prompt.contains("````openscad"))
        assertTrue(prompt.contains("cube([10, 10, 10]"))
        assertTrue(prompt.contains("import()"))
    }
}
