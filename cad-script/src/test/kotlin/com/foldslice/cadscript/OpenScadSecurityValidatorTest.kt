package com.foldslice.cadscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OpenScadSecurityValidatorTest {
    @Test
    fun blocksAllForbiddenFilesystemDirectives() {
        val forbiddenSamples =
            listOf(
                "import(\"secret.stl\");" to "import()",
                "import /* bypass */ (\"a.dxf\");" to "import()",
                "surface(file = \"height.png\");" to "surface()",
                "include <MCAD/boxes.scad>" to "include <...>",
                "use <other_lib.scad>" to "use <...>",
            )

        for ((script, expectedDirective) in forbiddenSamples) {
            try {
                OpenScadSecurityValidator.validate("// header\n$script\n")
                fail("Expected SecurityPolicyViolation for: $script")
            } catch (e: CadScriptException.SecurityPolicyViolation) {
                assertTrue("Expected '$expectedDirective' in message: ${e.message}", e.message.orEmpty().contains(expectedDirective))
                assertTrue("Expected line 2 in message: ${e.message}", e.message.orEmpty().contains("line 2"))
            }
        }
    }

    @Test
    fun allowsSafeCsgMentioningDirectivesInCommentsStringsAndIdentifiers() {
        val safeScript =
            """
            // Never use import("foo.stl") or include <bar.scad>
            /*
             * surface(file = "map.dat")
             * use <secret.scad>
             */
            note = "import(\"x.stl\") surface(\"y\") include <z> use <w>";
            important_size = 20;
            module my_import(s) {
                cube([s, s, s], center = true);
            }
            my_import(important_size);
            """.trimIndent()

        OpenScadSecurityValidator.validate(safeScript)
    }

    @Test
    fun parsesOpenScadErrorWarningAndParserDiagnostics() {
        val output =
            listOf(
                "Could not initialize localization (application path is '/').",
                "ERROR: Parser error: syntax error in file /input.scad, line 2",
                "WARNING: Ignoring unknown variable 'foo' in file /input.scad, line 7, column 11",
                "Parser error in file /input.scad, line 14: unexpected token",
                "ERROR: Current top level object is empty.",
                "WARNING: Object may not be a valid 2-manifold",
                "Total rendering time: 0:00:00.050",
            )

        val diagnostics = OpenScadSecurityValidator.parseDiagnostics(output)
        assertEquals(5, diagnostics.size)

        assertTrue(diagnostics[0].isError)
        assertEquals(2, diagnostics[0].line)
        assertNull(diagnostics[0].column)
        assertTrue(diagnostics[0].message.contains("syntax error"))

        assertFalse(diagnostics[1].isError)
        assertEquals(7, diagnostics[1].line)
        assertEquals(11, diagnostics[1].column)

        assertTrue(diagnostics[2].isError)
        assertEquals(14, diagnostics[2].line)

        assertTrue(diagnostics[3].isError)
        assertNull(diagnostics[3].line)

        assertFalse(diagnostics[4].isError)
        assertNull(diagnostics[4].line)
    }
}
