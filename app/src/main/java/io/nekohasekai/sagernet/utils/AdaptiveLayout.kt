package io.nekohasekai.sagernet.utils

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.nekohasekai.sagernet.ktx.FixedGridLayoutManager
import io.nekohasekai.sagernet.ktx.dp2px

/**
 * Material 3 adaptive window-size helpers based on live configuration width (dp).
 * Respects MikuBox's custom DPI overrides via [Configuration.screenWidthDp].
 */
object AdaptiveLayout {

    enum class WindowWidthClass {
        COMPACT,  // < 600dp
        MEDIUM,   // 600..839dp
        EXPANDED, // >= 840dp
    }

    const val MEDIUM_MIN_WIDTH_DP = 600
    const val EXPANDED_MIN_WIDTH_DP = 840
    const val DUAL_PANE_MIN_CONTENT_WIDTH_DP = 720
    const val NAVIGATION_RAIL_WIDTH_DP = 80
    const val PERMANENT_DRAWER_WIDTH_DP = 268
    const val BOTTOM_SHEET_MAX_WIDTH_DP = 600
    const val READABLE_FORM_MAX_WIDTH_DP = 760
    const val READABLE_LIST_MAX_WIDTH_DP = 840
    const val STATS_BAR_MAX_WIDTH_DP = 640

    fun widthClassOf(widthDp: Int): WindowWidthClass = when {
        widthDp >= EXPANDED_MIN_WIDTH_DP -> WindowWidthClass.EXPANDED
        widthDp >= MEDIUM_MIN_WIDTH_DP -> WindowWidthClass.MEDIUM
        else -> WindowWidthClass.COMPACT
    }

    fun isPortraitPhone(config: Configuration): Boolean =
        config.smallestScreenWidthDp in 1 until MEDIUM_MIN_WIDTH_DP &&
            config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            config.screenWidthDp < 720

    fun windowWidthClass(context: Context): WindowWidthClass =
        windowWidthClass(context.resources.configuration)

    fun windowWidthClass(config: Configuration): WindowWidthClass {
        if (isPortraitPhone(config)) return WindowWidthClass.COMPACT
        return widthClassOf(config.screenWidthDp)
    }

    fun isLargeScreen(context: Context): Boolean =
        windowWidthClass(context) != WindowWidthClass.COMPACT

    fun isExpanded(context: Context): Boolean =
        windowWidthClass(context) == WindowWidthClass.EXPANDED

    fun contentWidthDp(
        context: Context,
        config: Configuration = context.resources.configuration,
    ): Int {
        val screenW = config.screenWidthDp
        return when (windowWidthClass(config)) {
            WindowWidthClass.COMPACT -> screenW
            WindowWidthClass.MEDIUM -> (screenW - NAVIGATION_RAIL_WIDTH_DP).coerceAtLeast(0)
            WindowWidthClass.EXPANDED -> (screenW - PERMANENT_DRAWER_WIDTH_DP).coerceAtLeast(0)
        }
    }

    fun shouldUseDualPane(availableWidthDp: Int): Boolean =
        availableWidthDp >= DUAL_PANE_MIN_CONTENT_WIDTH_DP

    fun adaptiveSpanCount(
        availableWidthDp: Int,
        minItemWidthDp: Int = 340,
        maxSpan: Int = 3,
    ): Int {
        if (availableWidthDp < MEDIUM_MIN_WIDTH_DP || minItemWidthDp <= 0) return 1
        return (availableWidthDp / minItemWidthDp).coerceIn(1, maxSpan)
    }

    fun pxToDp(context: Context, px: Int): Int {
        val density = context.resources.displayMetrics.density
        if (density <= 0f) return px
        return (px / density).toInt()
    }

    /**
     * Unlocks rotation on tablets/foldables (smallestScreenWidthDp >= 600dp) while keeping
     * phones in portrait even if temporarily rotated or running custom DPI.
     */
    fun applyOrientationPolicy(activity: Activity, forcePortrait: Boolean = false) {
        if (forcePortrait) {
            if (activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            return
        }
        val config = activity.resources.configuration
        val isTabletOrFoldable = config.smallestScreenWidthDp >= MEDIUM_MIN_WIDTH_DP
        val target = if (isTabletOrFoldable) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }

    /**
     * Applies M3 max-width constraint to any [BottomSheetDialog] so sheets remain centered
     * and readable on tablets instead of stretching edge-to-edge.
     */
    fun applyBottomSheetMaxWidth(
        dialog: Dialog?,
        maxWidthDp: Int = BOTTOM_SHEET_MAX_WIDTH_DP,
    ) {
        val sheetDialog = dialog as? BottomSheetDialog ?: return
        val context = sheetDialog.context
        val screenWidthDp = context.resources.configuration.screenWidthDp
        val maxWidthPx = dp2px(maxWidthDp)

        sheetDialog.behavior.maxWidth = maxWidthPx
        if (screenWidthDp >= MEDIUM_MIN_WIDTH_DP) {
            sheetDialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            sheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.let { sheet ->
                    sheet.updateLayoutParams<ViewGroup.LayoutParams> {
                        if (this is FrameLayout.LayoutParams) {
                            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        }
                    }
                }
        }
        sheetDialog.window?.let { window ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    private fun resolveSpanForView(
        context: Context,
        availableWidthDp: Int,
        minItemWidthDp: Int,
        maxSpan: Int,
    ): Int {
        val config = context.resources.configuration
        if (isPortraitPhone(config) || config.screenWidthDp < MEDIUM_MIN_WIDTH_DP) return 1
        return adaptiveSpanCount(availableWidthDp, minItemWidthDp, maxSpan)
    }

    /**
     * Configures a [RecyclerView] with a [FixedGridLayoutManager] whose span count updates
     * automatically as the view width changes (rotation, split screen, dual-pane toggle).
     */
    fun attachAdaptiveGrid(
        recyclerView: RecyclerView,
        minItemWidthDp: Int = 340,
        maxSpan: Int = 3,
        initialWidthDp: Int = contentWidthDp(recyclerView.context),
        onSpanChanged: ((Int) -> Unit)? = null,
    ): FixedGridLayoutManager {
        val initialSpan = resolveSpanForView(
            recyclerView.context,
            initialWidthDp,
            minItemWidthDp,
            maxSpan,
        )
        val gridLayoutManager = FixedGridLayoutManager(recyclerView, initialSpan)
        recyclerView.layoutManager = gridLayoutManager
        onSpanChanged?.invoke(initialSpan)

        recyclerView.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newWidth = right - left
            val oldWidth = oldRight - oldLeft
            if (newWidth <= 0 || newWidth == oldWidth) return@addOnLayoutChangeListener
            val innerPx = (newWidth - view.paddingLeft - view.paddingRight).coerceAtLeast(0)
            val widthDp = pxToDp(view.context, innerPx)
            val targetSpan = resolveSpanForView(view.context, widthDp, minItemWidthDp, maxSpan)
            if (gridLayoutManager.spanCount != targetSpan) {
                gridLayoutManager.spanCount = targetSpan
                recyclerView.invalidateItemDecorations()
                onSpanChanged?.invoke(targetSpan)
            }
        }
        return gridLayoutManager
    }

    /**
     * Centers a content view horizontally and caps its width on wide screens via symmetric padding
     * or max-width layout params. Works cleanly inside FrameLayout/LinearLayout/ScrollView.
     */
    fun applyReadableHorizontalPadding(
        view: View,
        maxWidthDp: Int = READABLE_FORM_MAX_WIDTH_DP,
        basePaddingHorizontalDp: Int = 0,
    ) {
        val basePx = dp2px(basePaddingHorizontalDp)
        val maxPx = dp2px(maxWidthDp)

        fun update(containerWidth: Int) {
            if (containerWidth <= 0) return
            val extra = ((containerWidth - maxPx) / 2).coerceAtLeast(0)
            val pad = basePx + extra
            if (view.paddingLeft != pad || view.paddingRight != pad) {
                view.updatePadding(left = pad, right = pad)
            }
        }

        view.addOnLayoutChangeListener { v, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                update(right - left)
            }
        }
        view.post { update(view.width) }
    }

    /**
     * Caps a card or container's width inside a [FrameLayout] or [LinearLayout] while keeping it
     * centered horizontally when the parent is wider than [maxWidthDp].
     */
    fun applyMaxWidthCentered(
        view: View,
        maxWidthDp: Int = READABLE_FORM_MAX_WIDTH_DP,
        baseHorizontalMarginDp: Int = 16,
    ) {
        val baseMarginPx = dp2px(baseHorizontalMarginDp)
        val maxPx = dp2px(maxWidthDp)

        fun update(parentWidth: Int) {
            if (parentWidth <= 0) return
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val targetWidth = (parentWidth - baseMarginPx * 2).coerceAtMost(maxPx).coerceAtLeast(0)
            val sideMargin = ((parentWidth - targetWidth) / 2).coerceAtLeast(baseMarginPx)
            if (lp.width != targetWidth || lp.leftMargin != sideMargin || lp.rightMargin != sideMargin) {
                lp.width = targetWidth
                lp.leftMargin = sideMargin
                lp.rightMargin = sideMargin
                view.layoutParams = lp
            }
        }

        val parent = view.parent as? View ?: return
        parent.addOnLayoutChangeListener { p, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                update(p.width)
            }
        }
        parent.post { update(parent.width) }
    }

    /**
     * Applies horizontal system-bar + display-cutout insets so landscape tablets never render
     * interactive content behind camera cutouts or side navigation bars.
     */
    fun applyHorizontalSafeInsets(view: View) {
        val initialLeft = view.paddingLeft
        val initialRight = view.paddingRight
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(
                left = initialLeft + bars.left,
                right = initialRight + bars.right,
            )
            insets
        }
    }

    /**
     * Keeps a [GridLayoutManager] span count aligned with live container width (for fragments
     * that manage their own layout manager instance).
     */
    fun bindSpanCountToWidth(
        recyclerView: RecyclerView,
        layoutManager: GridLayoutManager,
        minItemWidthDp: Int = 256,
        maxSpan: Int = 3,
    ) {
        recyclerView.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            val w = right - left
            if (w <= 0 || w == oldRight - oldLeft) return@addOnLayoutChangeListener
            val innerPx = (w - view.paddingLeft - view.paddingRight).coerceAtLeast(0)
            val span = adaptiveSpanCount(pxToDp(view.context, innerPx), minItemWidthDp, maxSpan)
            if (layoutManager.spanCount != span) {
                layoutManager.spanCount = span
            }
        }
    }

    /**
     * Dynamically arranges a vertical [android.widget.LinearLayout]'s direct children into
     * 2-column horizontal rows when the container width reaches [minTwoColWidthDp], preserving
     * original View instances, IDs, and click listeners with zero XML duplication.
     */
    fun attachTwoColumnCards(
        container: android.widget.LinearLayout,
        minTwoColWidthDp: Int = 560,
        gapDp: Int = 12,
        outerHorizontalPaddingDp: Int = 16,
    ) {
        val originalChildren = ArrayList<View>(container.childCount)
        for (i in 0 until container.childCount) {
            originalChildren.add(container.getChildAt(i))
        }
        if (originalChildren.size < 2) return

        val gapPx = dp2px(gapDp)
        val halfGapPx = gapPx / 2
        val outerPx = dp2px(outerHorizontalPaddingDp)
        var currentTwoCol: Boolean? = null

        fun relayout(widthPx: Int) {
            if (widthPx <= 0) return
            val twoCol = pxToDp(container.context, widthPx) >= minTwoColWidthDp
            if (currentTwoCol == twoCol) return
            currentTwoCol = twoCol

            container.removeAllViews()
            if (twoCol) {
                container.updatePadding(left = outerPx, right = outerPx, top = dp2px(8))
                originalChildren.chunked(2).forEach { pair ->
                    val row = android.widget.LinearLayout(container.context).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    pair.forEachIndexed { idx, child ->
                        (child.parent as? ViewGroup)?.removeView(child)
                        val lp = android.widget.LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        ).apply {
                            topMargin = halfGapPx
                            bottomMargin = halfGapPx
                            leftMargin = if (idx == 0) 0 else halfGapPx
                            rightMargin = if (idx == 0) halfGapPx else 0
                        }
                        child.layoutParams = lp
                        row.addView(child)
                    }
                    if (pair.size == 1) {
                        val spacer = View(container.context).apply {
                            layoutParams = android.widget.LinearLayout.LayoutParams(
                                0,
                                0,
                                1f,
                            ).apply {
                                leftMargin = halfGapPx
                            }
                        }
                        row.addView(spacer)
                    }
                    container.addView(row)
                }
            } else {
                container.updatePadding(left = 0, right = 0, top = 0)
                originalChildren.forEachIndexed { idx, child ->
                    (child.parent as? ViewGroup)?.removeView(child)
                    val lp = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        leftMargin = outerPx
                        rightMargin = outerPx
                        topMargin = if (idx == 0) outerPx else dp2px(8)
                        bottomMargin = dp2px(8)
                    }
                    child.layoutParams = lp
                    container.addView(child)
                }
            }
        }

        container.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                container.post { relayout(right - left) }
            }
        }
        container.post { relayout(container.width) }
    }
}
