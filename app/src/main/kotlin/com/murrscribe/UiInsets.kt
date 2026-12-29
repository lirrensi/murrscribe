package com.murrscribe

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Edge-to-edge shelf: pads [root] by the system bars (status bar top,
 * gesture/nav bar bottom) so a top app bar sits *below* the status bar
 * and scrolling content never hides under the navigation bar. Applied to
 * the screen root (LinearLayout incl. toolbar), once per activity.
 */
fun View.applySystemBarInsets() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    // Set before the window attaches (in onCreate), so the first insets
    // dispatch already lands here — no explicit request needed.
}
