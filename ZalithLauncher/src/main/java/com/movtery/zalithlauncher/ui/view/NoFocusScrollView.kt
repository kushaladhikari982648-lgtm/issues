package com.movtery.zalithlauncher.ui.view

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.widget.EditText
import android.widget.ScrollView

/**
 * A [ScrollView] that only scrolls because the player dragged it.
 *
 * Every settings page is a `ScrollView` inside a [androidx.viewpager2.widget.ViewPager2]. A `SeekBar` is
 * focusable, so touching one focuses it, and `ScrollView` then scrolls itself to reveal the focused view
 * (`scrollToDescendant()` -> `requestChildRectangleOnScreen()` -> `computeScrollDeltaToGetChildRectOnScreen()`)
 * and again from `onLayout()` while the layout is dirty. Pressing the Virtual Mouse Scale slider therefore
 * snapped the page away from the row the player was adjusting on every touch, which also moved the thumb out
 * from under the finger.
 *
 * `descendantFocusability="blocksDescendants"` cannot be used: the EditText rows need focus. Instead the
 * focus-driven scroll is disabled, and kept only for an EditText — the one case where revealing the focused
 * field matters, because the keyboard would otherwise cover the text the player is typing. Drags, flings and
 * explicit `scrollTo()` calls are untouched.
 */
class NoFocusScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    /**
     * The scroll a focus request may cause: only towards a focused [EditText]. Everything else gets 0, so no
     * scroll happens (the value is the pixel distance ScrollView wanted to scroll by).
     */
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?): Int {
        if (!isEditTextFocused(this)) return 0
        return super.computeScrollDeltaToGetChildRectOnScreen(rect)
    }

    override fun requestChildRectangleOnScreen(child: View?, rectangle: Rect?, immediate: Boolean): Boolean {
        if (!isEditTextFocused(this)) return false
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }

    private fun isEditTextFocused(view: View): Boolean {
        return view.findFocus() is EditText
    }
}
