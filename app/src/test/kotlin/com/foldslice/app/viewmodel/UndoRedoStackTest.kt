package com.foldslice.app.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoRedoStackTest {
    @Test
    fun enforcesMaxCapacityAndClearsRedoOnNewPush() {
        val stack = UndoRedoStack<Int>(maxEntries = UndoRedoStack.DEFAULT_MAX_ENTRIES)
        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
        assertNull(stack.undo(0))
        assertNull(stack.redo(0))

        for (i in 0 until 60) {
            stack.push(i)
        }
        assertEquals(50, stack.undoSize)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)

        assertEquals(59, stack.undo(60))
        assertEquals(58, stack.undo(59))
        assertTrue(stack.canRedo)
        assertEquals(59, stack.redo(58))

        // Pushing a new state discards redo history.
        stack.push(100)
        assertFalse(stack.canRedo)
        assertEquals(0, stack.redoSize)

        var poppedCount = 0
        var cur = 101
        while (stack.canUndo) {
            cur = requireNotNull(stack.undo(cur))
            poppedCount += 1
        }
        assertEquals(50, poppedCount)
    }
}
