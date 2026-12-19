package io.github.ethanbird.senseime.service

import android.app.Activity
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecentChoiceTest {
    @Test fun replaceOnlyOriginalRangeAndNeverDeleteBeforeSelectionSucceeds() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val field = EditText(host).apply { setText("发给澄澈"); setSelection(4) }
        val target = object : BaseInputConnection(field, true) {
            override fun getEditable() = field.editableText
        }
        val choice = RecentChoice(-2, 3, target, 2, "澄澈", "chengche", emptyList(), "", 500L)
        assertFalse(choice.valid(4, target, 4, 4, 200L))
        assertFalse(choice.valid(3, target, 2, 4, 200L))
        assertFalse(choice.valid(3, target, 4, 4, 501L))
        assertTrue(choice.valid(3, target, 4, 4, 200L))
        assertFalse(choice.replace("程彻") { false })
        assertEquals("发给澄澈", field.text.toString())
        assertTrue(choice.replace("程彻") { true })
        assertEquals("发给程彻", field.text.toString())
        assertFalse(choice.valid(3, target, 4, 4, 201L))
        assertFalse(choice.replace("误写") { true })
        assertEquals("发给程彻", field.text.toString())
    }
}
