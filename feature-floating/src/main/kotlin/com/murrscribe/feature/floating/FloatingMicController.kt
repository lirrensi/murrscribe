package com.murrscribe.feature.floating

import com.murrscribe.core.TextSink

/**
 * Floating-mic mode door (HumType-style): overlay mic button hosted by the
 * Accessibility service + a microphone foreground capture host, feeding the
 * same DictationCoordinator as the IME door.
 *
 * Status: **placeholder until the FGS spike** (starting a microphone FGS
 * from an overlay tap on API 34–36 is the gating unknown) and the IME-side
 * build works. Declared separately from :app on purpose: the whole door —
 * bubble UI, target snapshot/guard, ranked insertion sinks — lands here
 * without touching the IME door. See README.md in this module.
 */
object FloatingMicController {
    const val STATUS: String =
        "floating mode not built yet — pending mic-FGS spike (see feature-floating/README.md)"
}

/** Insertion sink seam for the floating door (AccessibilityInputConnection etc.). */
fun interface AccessibilityTextSink : TextSink
