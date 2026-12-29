package com.foldslice.cadscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenScadCustomizerParserTest {
    private val sampleScript =
        """
        // Parametric electronics box
        /* [Dimensions] */
        wall_thickness = 3.0; // [1.0:0.5:6.0]
        rib_count = 5; // [1:10]
        outer_dia = 40;

        /* [Style] */
        style = "rounded"; // [rounded, chamfer, flat]
        count = 3; // [2, 3, 4, 6]
        add_lid = true;

        /* [Hidden] */
        internal_eps = 0.01;
        debug_flag = false;

        /* [Mounting] */
        hole_dia = 3.2; // [2.0:0.2:8.0]

        module enclosure() {
            module_local = 99; // [1:100]
            cube([outer_dia, outer_dia, 20]);
        }

        helper_after_module = 123; // [100:200]
        """.trimIndent()

    @Test
    fun parsesRangesDropdownsBooleansPlainNumbersGroupsAndSkipsHiddenAndAfterModule() {
        val params = OpenScadCustomizerParser.parse(sampleScript)
        assertEquals(7, params.size)

        val wall = params[0]
        assertEquals("wall_thickness", wall.name)
        assertEquals("Wall Thickness", wall.label)
        assertEquals("Dimensions", wall.group)
        assertEquals(CustomizerParamType.NUMBER, wall.type)
        assertEquals("3.0", wall.currentValue)
        assertEquals(1.0, wall.min)
        assertEquals(0.5, wall.step)
        assertEquals(6.0, wall.max)

        val ribs = params[1]
        assertEquals("rib_count", ribs.name)
        assertEquals(CustomizerParamType.NUMBER, ribs.type)
        assertEquals(1.0, ribs.min)
        assertEquals(1.0, ribs.step)
        assertEquals(10.0, ribs.max)

        val outerDia = params[2]
        assertEquals("outer_dia", outerDia.name)
        assertEquals(CustomizerParamType.NUMBER, outerDia.type)
        assertEquals("40", outerDia.currentValue)
        assertNull(outerDia.min)
        assertNull(outerDia.max)
        assertNull(outerDia.step)

        val style = params[3]
        assertEquals("style", style.name)
        assertEquals("Style", style.group)
        assertEquals(CustomizerParamType.STRING_OPTION, style.type)
        assertEquals("rounded", style.currentValue)
        assertEquals(listOf("rounded", "chamfer", "flat"), style.options)

        val count = params[4]
        assertEquals("count", count.name)
        assertEquals(CustomizerParamType.STRING_OPTION, count.type)
        assertEquals("3", count.currentValue)
        assertEquals(listOf("2", "3", "4", "6"), count.options)

        val addLid = params[5]
        assertEquals("add_lid", addLid.name)
        assertEquals(CustomizerParamType.BOOLEAN, addLid.type)
        assertEquals("true", addLid.currentValue)

        val holeDia = params[6]
        assertEquals("hole_dia", holeDia.name)
        assertEquals("Mounting", holeDia.group)
        assertEquals(2.0, holeDia.min)
        assertEquals(0.2, holeDia.step)
        assertEquals(8.0, holeDia.max)
    }

    @Test
    fun applyParameterValuesPreservesInlineCommentsLineEndingsAndHiddenAndModuleSections() {
        val crlfScript = sampleScript.replace("\n", "\r\n")
        val updated =
            OpenScadCustomizerParser.applyParameterValues(
                source = crlfScript,
                overrides =
                mapOf(
                    "wall_thickness" to "4.5",
                    "style" to "chamfer",
                    "count" to "6",
                    "add_lid" to "false",
                    "internal_eps" to "0.99",
                    "module_local" to "1",
                    "helper_after_module" to "200",
                ),
            )

        assertTrue(updated.contains("wall_thickness = 4.5; // [1.0:0.5:6.0]\r\n"))
        assertTrue(updated.contains("style = \"chamfer\"; // [rounded, chamfer, flat]\r\n"))
        assertTrue(updated.contains("count = 6; // [2, 3, 4, 6]\r\n"))
        assertTrue(updated.contains("add_lid = false;\r\n"))
        // Hidden parameter and post-module assignments must stay untouched.
        assertTrue(updated.contains("internal_eps = 0.01;\r\n"))
        assertTrue(updated.contains("module_local = 99; // [1:100]\r\n"))
        assertTrue(updated.contains("helper_after_module = 123; // [100:200]"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun applyParameterValuesRejectsCodeInjectionIntoNumericParameter() {
        OpenScadCustomizerParser.applyParameterValues(
            source = "wall_thickness = 3.0; // [1:6]\n",
            overrides = mapOf("wall_thickness" to "3; import(\"secret.stl\")"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun applyParameterValuesRejectsInvalidBooleanValue() {
        OpenScadCustomizerParser.applyParameterValues(
            source = "add_lid = true;\n",
            overrides = mapOf("add_lid" to "maybe"),
        )
    }

    @Test
    fun stopsAtFunctionDeclarationAndEscapesStringOverrides() {
        val script =
            """
            label = "box"; // [box, tray]
            function helper(x) = x * 2;
            later = 10;
            """.trimIndent()

        val params = OpenScadCustomizerParser.parse(script)
        assertEquals(1, params.size)
        val updated = OpenScadCustomizerParser.applyParameterValues(script, mapOf("label" to "a\"b\\c"))
        assertTrue(updated.contains("""label = "a\"b\\c"; // [box, tray]"""))
    }
}
