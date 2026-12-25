package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.annotation.LayoutRes
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import io.nekohasekai.sagernet.R

interface NavigationHost {
    fun showNavigationSheet()
    fun isPersistentNavigationVisible(): Boolean = false
}

open class ToolbarFragment : Fragment {

    constructor() : super()
    constructor(@LayoutRes contentLayoutId: Int) : super(contentLayoutId)

    lateinit var toolbar: Toolbar

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar = view.findViewById(R.id.toolbar)
        syncNavigationIcon()

        toolbar.setNavigationOnClickListener {
            val act = activity
            if (act is NavigationHost) {
                if (!act.isPersistentNavigationVisible()) {
                    act.showNavigationSheet()
                }
            } else {
                act?.onBackPressed()
            }
        }
    }

    protected fun isToolbarInitialized(): Boolean = ::toolbar.isInitialized

    open fun syncNavigationIcon() {
        if (!isToolbarInitialized()) return
        val act = activity
        if (act is NavigationHost && act.isPersistentNavigationVisible()) {
            toolbar.navigationIcon = null
        } else {
            toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
        }
    }

    open fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = false
    open fun onBackPressed(): Boolean = false
}