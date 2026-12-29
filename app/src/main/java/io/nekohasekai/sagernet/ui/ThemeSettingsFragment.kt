package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.CollapsingToolbarLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.bindSecondaryStatsBar

class ThemeSettingsFragment : ToolbarFragment(R.layout.layout_settings_dual_pane) {

    private var dualPaneController: DualPaneSettingsController? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)

        val collapsingToolbar =
            view.findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        collapsingToolbar.title = getString(R.string.uwu_miku_ui)

        val existing = childFragmentManager.findFragmentById(R.id.settings) as? ThemeSettingsPreferenceFragment
        val fragment = existing ?: ThemeSettingsPreferenceFragment().also {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings, it)
                .commitAllowingStateLoss()
        }

        view.post {
            if (!isAdded || getView() == null) return@post
            childFragmentManager.executePendingTransactions()
            val prefFragment = childFragmentManager.findFragmentById(R.id.settings)
                as? ThemeSettingsPreferenceFragment ?: fragment
            dualPaneController = DualPaneSettingsController(view, prefFragment).also {
                it.attach()
            }

            prefFragment.listView?.let { prefRecycler ->
                bindSecondaryStatsBar(prefRecycler)
            }
        }
    }
}