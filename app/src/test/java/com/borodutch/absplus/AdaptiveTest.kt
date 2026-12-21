package com.borodutch.absplus

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigationrail.NavigationRailView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tablets and foldables: the rail on wide windows, and a fold or rotation that keeps the page, its stack and its grid. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp")
class AdaptiveTest {
    @Before fun resetSession() {
        Abs.init(RuntimeEnvironment.getApplication())
        Abs.logout()
    }

    private fun Main.call(name: String, vararg args: Any) {
        val m = Main::class.java.declaredMethods.single { it.name == name }
        m.isAccessible = true
        m.invoke(this, *args)
    }
    private fun <T> Main.field(name: String) = Main::class.java.getDeclaredField(name).let { it.isAccessible = true; @Suppress("UNCHECKED_CAST") (it.get(this) as T) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    @Test fun foldingKeepsThePageAndSwapsRailForBar() {
        val controller = Robolectric.buildActivity(Main::class.java).create()
        val a = controller.get()
        (a.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_START)
        val rail = a.field<NavigationRailView>("rail")
        val bar = a.field<BottomNavigationView>("bar")
        val railFoot = a.field<View>("railFoot") // Feedback at the rail's foot
        assertFalse("no tabs while signed out", rail.isVisible || bar.isVisible || railFoot.isVisible)

        val cards = (0..99).map { Card("id$it", "Title $it", "Author") }
        a.call("push", { a.call("shelf", "Shelf", cards, 1f) })
        a.call("push", { a.call("shelf", "Details", cards.take(1), 1f) })
        assertTrue(rail.isVisible && railFoot.isVisible); assertFalse(bar.isVisible)
        val page = a.field<FrameLayout>("content").getChildAt(0)
        val grid = views(page).filterIsInstance<RecyclerView>().single()
        assertEquals(8, (grid.layoutManager as GridLayoutManager).spanCount)
        val depth = a.field<ArrayDeque<*>>("stack").size

        // Fold to the cover display: handled in place (configChanges), so nothing is rebuilt or popped.
        RuntimeEnvironment.setQualifiers("w400dp-h800dp")
        controller.configurationChange(Configuration(a.resources.configuration))
        assertSame(a, controller.get())
        assertFalse(rail.isVisible || railFoot.isVisible); assertTrue(bar.isVisible)
        assertSame(page, a.field<FrameLayout>("content").getChildAt(0))
        assertEquals(4, (grid.layoutManager as GridLayoutManager).spanCount)
        assertEquals(depth, a.field<ArrayDeque<*>>("stack").size)
    }

    @Test fun recentlyPlayedAndTitleHeaderFollowTheirOwnWidth() {
        val c = RuntimeEnvironment.getApplication()
        fun measure(v: View, w: Int) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, w, v.measuredHeight)
        }
        val cols = Columns(c, 560).apply { repeat(3) { addView(View(c).apply { minimumHeight = 50 }) } }
        measure(cols, 1000)
        assertEquals(100, cols.measuredHeight) // two rows of two
        assertEquals(500, cols.getChildAt(1).left)
        measure(cols, 400)
        assertEquals(150, cols.measuredHeight) // one column
        assertEquals(0, cols.getChildAt(1).left)
        val one = Columns(c, 560).apply { addView(View(c)) }
        measure(one, 1000)
        assertEquals(1000, one.getChildAt(0).measuredWidth) // a lone empty message keeps the whole width

        val flip = Flip(c, { it >= 560 }) { side, _ -> getChildAt(1).layoutParams = LinearLayout.LayoutParams(if (side) 0 else -1, -2, if (side) 1f else 0f) }
            .apply { addView(View(c), LinearLayout.LayoutParams(100, 100)); addView(View(c)) }
        measure(flip, 1000)
        assertEquals(LinearLayout.HORIZONTAL, flip.orientation)
        assertEquals(900, flip.getChildAt(1).measuredWidth)
        measure(flip, 400)
        assertEquals(LinearLayout.VERTICAL, flip.orientation)
        assertEquals(400, flip.getChildAt(1).measuredWidth)
    }
}
