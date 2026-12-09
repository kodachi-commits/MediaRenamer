package com.mediarenamer.app

/**
 * System-bar inset handling. Android 15 (API 35) enforces edge-to-edge for apps targeting 35, so the
 * content must pad itself by the bar sizes. Older versions already lay content out inside the bars,
 * so adding inset padding there would double it.
 */
object Insets {
    const val EDGE_TO_EDGE_SDK = 35

    fun needsManualInsets(sdkInt: Int): Boolean = sdkInt >= EDGE_TO_EDGE_SDK

    /** Padding = the layout's own padding plus the bar inset, only when insets are not already applied. */
    fun padding(sdkInt: Int, base: Int, inset: Int): Int = if (needsManualInsets(sdkInt)) base + maxOf(inset, 0) else base
}
