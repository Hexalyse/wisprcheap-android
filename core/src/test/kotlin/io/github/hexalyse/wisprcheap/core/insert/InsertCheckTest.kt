package io.github.hexalyse.wisprcheap.core.insert

import io.github.hexalyse.wisprcheap.core.insert.InsertCheck.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InsertCheckTest {
    private val before = FieldView(beforeCursor = "Hi ", cursor = 3, text = "Hi ")

    @Test
    fun textChangedByTheAppIsNotInsertedAgain() {
        assertEquals(Outcome.INSERTED, InsertCheck.outcome(before, FieldView("Hi there.", 9, "Hi there.")))
        // Inserted "there" and the app corrected it, or dropped a line break: still inserted.
        assertEquals(Outcome.INSERTED, InsertCheck.outcome(before, FieldView("Hi There", 8, "Hi There")))
        // A chat app that sent the text and emptied the field.
        assertEquals(Outcome.INSERTED, InsertCheck.outcome(before, FieldView("", 0, "")))
    }

    @Test
    fun onlyAnIdenticalFieldAllowsAnotherMethod() {
        assertEquals(Outcome.UNCHANGED, InsertCheck.outcome(before, before.copy()))
        assertEquals(Outcome.UNCHANGED, InsertCheck.outcome(before, FieldView(text = "Hi ")))
        // Repeated text looks the same before the cursor, but the cursor moved.
        assertEquals(Outcome.INSERTED, InsertCheck.outcome(FieldView("ha ha ", 60), FieldView("ha ha ", 63)))
    }

    @Test
    fun fieldsThatCannotBeRead() {
        assertTrue(FieldView().isUnreadable)
        assertEquals(Outcome.UNKNOWN, InsertCheck.outcome(FieldView(), before))
        assertEquals(Outcome.UNKNOWN, InsertCheck.outcome(before, FieldView()))
    }

    @Test
    fun onlyTheAppWhereTheRecordingStarted() {
        assertTrue(InsertCheck.isRightApp("com.whatsapp", "com.whatsapp"))
        assertFalse(InsertCheck.isRightApp("com.whatsapp", "com.android.chrome"))
        assertTrue(InsertCheck.isRightApp(null, "com.whatsapp"))
        assertTrue(InsertCheck.isRightApp("com.whatsapp", null))
    }
}
