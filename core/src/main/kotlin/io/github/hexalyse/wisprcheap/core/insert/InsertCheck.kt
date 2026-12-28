package io.github.hexalyse.wisprcheap.core.insert

/** What can be read of a text field; null = the app doesn't tell. */
data class FieldView(
    /** Some of the text just before the cursor (or before the selection). */
    val beforeCursor: String? = null,
    /** Position of the cursor in the text. */
    val cursor: Int? = null,
    val text: String? = null,
) {
    val isUnreadable: Boolean get() = beforeCursor == null && cursor == null && text == null
}

/**
 * Tells whether an insertion worked. Apps may change the text they receive (autocorrection, capitals, line breaks,
 * length limit), so looking for that exact text would report a failure, and the next method would insert it twice.
 * Any change in the field counts: only a field that is still exactly the same proves that nothing was inserted.
 */
object InsertCheck {
    enum class Outcome { INSERTED, UNCHANGED, UNKNOWN }

    fun outcome(before: FieldView, after: FieldView): Outcome {
        val same = listOfNotNull(
            same(before.beforeCursor, after.beforeCursor),
            same(before.cursor, after.cursor),
            same(before.text, after.text),
        )
        return when {
            same.isEmpty() -> Outcome.UNKNOWN
            same.all { it } -> Outcome.UNCHANGED
            else -> Outcome.INSERTED
        }
    }

    private fun <T : Any> same(a: T?, b: T?): Boolean? = if (a == null || b == null) null else a == b

    /**
     * Whether the text can go in a field of [current]: only the app where the recording started. The user may have
     * moved to another one while it was processed. Null = unknown (no text field at the start).
     */
    fun isRightApp(recordedIn: String?, current: String?): Boolean =
        recordedIn == null || current == null || recordedIn == current
}
