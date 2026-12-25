package io.nekohasekai.sagernet.ui

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceCategory
import com.takisoft.preferencex.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.AdaptiveLayout

/**
 * Splits a [PreferenceFragmentCompat]'s top-level [PreferenceCategory] sections into a
 * left category rail and right filtered detail pane when the available content width is
 * at least [AdaptiveLayout.DUAL_PANE_MIN_CONTENT_WIDTH_DP]. All Preference objects and
 * listeners remain intact; only category visibility is toggled.
 */
class DualPaneSettingsController(
    private val rootView: View,
    private val preferenceFragment: PreferenceFragmentCompat,
) {
    private val contentRow: View = rootView.findViewById(R.id.settings_content_row)
    private val categoryPane: ScrollView = rootView.findViewById(R.id.settings_category_pane)
    private val categoryList: LinearLayout = rootView.findViewById(R.id.settings_category_list)
    private val divider: View = rootView.findViewById(R.id.settings_pane_divider)
    private val settingsContainer: View = rootView.findViewById(R.id.settings)

    private val categories = mutableListOf<PreferenceCategory>()
    private val originalVisibility = mutableMapOf<PreferenceCategory, Boolean>()
    private val rowViews = mutableListOf<TextView>()
    private var selectedIndex: Int = 0
    private var dualPaneActive: Boolean? = null

    fun attach() {
        captureCategories()
        contentRow.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                updateMode(right - left)
            }
        }
        contentRow.post { updateMode(contentRow.width) }
    }

    private fun captureCategories() {
        val screen = preferenceFragment.preferenceScreen ?: return
        categories.clear()
        originalVisibility.clear()
        for (i in 0 until screen.preferenceCount) {
            val pref = screen.getPreference(i)
            if (pref is PreferenceCategory) {
                val visible = pref.isVisible
                originalVisibility[pref] = visible
                if (visible) {
                    categories.add(pref)
                }
            }
        }
    }

    private fun updateMode(widthPx: Int) {
        if (widthPx <= 0) return
        if (categories.isEmpty()) {
            captureCategories()
        }
        if (categories.isEmpty()) return
        val widthDp = AdaptiveLayout.pxToDp(rootView.context, widthPx)
        val shouldDual = categories.size >= 2 && AdaptiveLayout.shouldUseDualPane(widthDp)
        if (dualPaneActive == shouldDual) {
            if (!shouldDual) {
                applySinglePaneReadablePadding(widthPx)
            }
            return
        }
        dualPaneActive = shouldDual

        categoryPane.isVisible = shouldDual
        divider.isVisible = shouldDual

        if (shouldDual) {
            settingsContainer.setPadding(0, 0, 0, 0)
            buildCategoryRows()
            selectCategory(selectedIndex.coerceIn(0, (categories.size - 1).coerceAtLeast(0)))
        } else {
            restoreAllCategoryVisibilities()
            applySinglePaneReadablePadding(widthPx)
        }
    }

    private fun applySinglePaneReadablePadding(containerWidthPx: Int) {
        val maxPx = AdaptiveLayout.dpToPx(rootView.context, AdaptiveLayout.READABLE_FORM_MAX_WIDTH_DP)
        val extra = ((containerWidthPx - maxPx) / 2).coerceAtLeast(0)
        settingsContainer.setPadding(extra, 0, extra, 0)
    }

    private fun buildCategoryRows() {
        val inflater = LayoutInflater.from(rootView.context)
        categoryList.removeAllViews()
        rowViews.clear()
        categories.forEachIndexed { index, category ->
            val row = inflater.inflate(R.layout.item_side_pane_row, categoryList, false) as TextView
            row.text = category.title ?: category.key
            row.setOnClickListener { selectCategory(index) }
            rowViews.add(row)
            categoryList.addView(row)
        }
    }

    private fun selectCategory(index: Int) {
        if (categories.isEmpty()) return
        selectedIndex = index.coerceIn(0, categories.lastIndex)
        val activeCategory = categories[selectedIndex]

        categories.forEach { category ->
            category.isVisible = (category === activeCategory)
        }

        val ctx = rootView.context
        val activeColor = ctx.getColorAttr(R.attr.colorOnSecondaryContainer)
        val inactiveColor = ctx.getColorAttr(R.attr.colorOnSurfaceVariant)
        rowViews.forEachIndexed { i, view ->
            val selected = i == selectedIndex
            view.isSelected = selected
            view.setTextColor(if (selected) activeColor else inactiveColor)
            view.setTypeface(view.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }

        preferenceFragment.listView?.scrollToPosition(0)
    }

    private fun restoreAllCategoryVisibilities() {
        originalVisibility.forEach { (category, wasVisible) ->
            category.isVisible = wasVisible
        }
    }
}

private fun AdaptiveLayout.dpToPx(context: android.content.Context, dp: Int): Int {
    val density = context.resources.displayMetrics.density
    return (dp * density).toInt()
}
