package com.foldslice.app.viewmodel

/**
 * Bounded immutable snapshot undo/redo stack (default capacity 50 states).
 */
class UndoRedoStack<T>(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val undoEntries = ArrayDeque<T>()
    private val redoEntries = ArrayDeque<T>()

    init {
        require(maxEntries > 0) { "maxEntries must be positive, got $maxEntries." }
    }

    val canUndo: Boolean
        get() = undoEntries.isNotEmpty()

    val canRedo: Boolean
        get() = redoEntries.isNotEmpty()

    val undoSize: Int
        get() = undoEntries.size

    val redoSize: Int
        get() = redoEntries.size

    /**
     * Records [previousState] prior to a mutation and clears the redo history.
     */
    fun push(previousState: T) {
        if (undoEntries.size >= maxEntries) {
            undoEntries.removeFirst()
        }
        undoEntries.addLast(previousState)
        redoEntries.clear()
    }

    /**
     * Pops and returns the most recent undo snapshot, pushing [currentState] onto the redo stack.
     */
    fun undo(currentState: T): T? {
        if (undoEntries.isEmpty()) {
            return null
        }
        val previous = undoEntries.removeLast()
        if (redoEntries.size >= maxEntries) {
            redoEntries.removeFirst()
        }
        redoEntries.addLast(currentState)
        return previous
    }

    /**
     * Pops and returns the next redo snapshot, pushing [currentState] onto the undo stack.
     */
    fun redo(currentState: T): T? {
        if (redoEntries.isEmpty()) {
            return null
        }
        val next = redoEntries.removeLast()
        if (undoEntries.size >= maxEntries) {
            undoEntries.removeFirst()
        }
        undoEntries.addLast(currentState)
        return next
    }

    fun clear() {
        undoEntries.clear()
        redoEntries.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 50
    }
}
