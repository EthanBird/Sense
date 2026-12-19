package io.github.ethanbird.senseime.service

import android.app.Activity
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import io.github.ethanbird.senseime.ui.SenseKeyboardView
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Drive the actual IME view and its main-looper hold timer, not a substitute tap reducer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h820dp-mdpi")
class KeyboardTouchFlowTest {
    private lateinit var view: SenseKeyboardView
    private val events = mutableListOf<String>()
    private var x = 0f
    private var y = 0f
    private var down = 0L

    @Before fun showCandidates() {
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = SenseKeyboardView(host)
        host.setContentView(view, android.view.ViewGroup.LayoutParams(390, 340))
        // Settle the host's initial layout before pressing. A real resize cancels active pointers.
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        view.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(340, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 390, 340)
        view.candidateListener = { rev, i -> events.add("tap:$rev:$i") }
        view.candidateHoldListener = { rev, i -> events.add("hold:$rev:$i"); true }
        view.updateComposing(100L, "chengche", listOf("程彻", "澄澈", "乘车", "成车", "程车", "城车", "乘车人"))
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        // These two debug accessors are internal to the UI module.
        val methods = view.javaClass.declaredMethods
        val rect = methods.single { it.name.startsWith("candidateViewportBoundsForTesting") }
            .invoke(view) as RectF
        val hit = methods.single { it.name.startsWith("candidateSourceIndexAtForTesting") }
        y = rect.centerY()
        val found = (rect.left.toInt()..rect.right.toInt()).filter { hit.invoke(view, it.toFloat(), y) == 0 }
        x = found[found.size / 2].toFloat()
    }

    private fun touch(action: Int, px: Float = x) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val event = MotionEvent.obtain(down, now, action, px, y, 0)
        try { view.onTouchEvent(event) } finally { event.recycle() }
    }

    private fun waitForHold() = shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)

    private fun pendingVisible(): Boolean {
        val metrics = view.javaClass.getDeclaredField("metrics").apply { isAccessible = true }.get(view)
        return metrics.javaClass.getDeclaredField("pendingVisible").apply { isAccessible = true }.getBoolean(metrics)
    }

    @Test fun delayThresholdAndEarlyTapsNeverReplayAnOldHitOnTheNewList() {
        for (delay in listOf(0L, 50L, 150L, 500L)) {
            val revision = 101L + delay
            view.updateComposition(revision, "chengchen")
            shadowOf(Looper.getMainLooper()).idleFor(delay, TimeUnit.MILLISECONDS)
            assertEquals(delay >= 80L, pendingVisible())
            touch(MotionEvent.ACTION_DOWN)
            assertEquals(true, pendingVisible())
            view.updateComposing(revision, "chengchen", listOf("称臣", "成陈"))
            touch(MotionEvent.ACTION_UP)
            assertEquals(false, pendingVisible())
            assertEquals(emptyList<String>(), events)
        }
    }

    @Test fun holdConsumesTheReleaseAndShortTapStillWorks() {
        touch(MotionEvent.ACTION_DOWN)
        waitForHold()
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("hold:100:0"), events)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("hold:100:0", "tap:100:0"), events)
    }

    @Test fun newRevisionNeverInheritsAnOlderPress() {
        touch(MotionEvent.ACTION_DOWN)
        view.updateComposing(101L, "chengchen", listOf("称臣", "成陈"))
        waitForHold()
        touch(MotionEvent.ACTION_UP)
        assertEquals(emptyList<String>(), events)
    }

    @Test fun cancellingOrScrollingDisarmsBothHoldAndSelection() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_CANCEL)
        waitForHold()
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE, x + 100f)
        waitForHold()
        touch(MotionEvent.ACTION_UP, x + 100f)
        assertEquals(emptyList<String>(), events)
    }
}
