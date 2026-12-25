package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.MenuItem
import android.os.RemoteException
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.annotation.IdRes
import androidx.appcompat.widget.TooltipCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceDataStore
import com.airbnb.lottie.LottieAnimationView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.gif.GifOptions
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.target.Target
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomappbar.BottomAppBar.FAB_ALIGNMENT_MODE_CENTER
import com.google.android.material.bottomappbar.BottomAppBar.FAB_ALIGNMENT_MODE_END
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutMainBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.PluginEntry
import io.nekohasekai.sagernet.group.GroupInterfaceAdapter
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.AdaptiveLayout
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.showBlur
import io.nekohasekai.sagernet.widget.FabStyle
import moe.matsuri.nb4a.utils.Util
import io.nekohasekai.sagernet.ui.toolbar.NavMenuController

class MainActivity : ThemedActivity(),
    SagerConnection.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationHost {

    override val handleDefaultWindowInsets = false

    lateinit var binding: LayoutMainBinding
    private lateinit var navMenuController: NavMenuController

    private val TAG_SHEET_DEFAULT = "DEFAULT_BANNER_SHEET"
    private val KEY_CURRENT_NAV_ID = "current_nav_id"
    private var currentNavId: Int = R.id.nav_configuration
    private var currentWidthClass = AdaptiveLayout.WindowWidthClass.COMPACT
    private val railItemViews = linkedMapOf<Int, View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutMainBinding.inflate(layoutInflater)
        
        navMenuController = NavMenuController(this)

        when (DataStore.fabStyle) {
            FabStyle.End -> {
                binding.stats.fabAlignmentMode = FAB_ALIGNMENT_MODE_END
                binding.stats.fabCradleMargin = dp2px(5).toFloat()
                binding.stats.fabCradleRoundedCornerRadius = dp2px(6).toFloat()
                binding.stats.cradleVerticalOffset = 0F
            }
            FabStyle.Center -> {
                binding.stats.fabAlignmentMode = FAB_ALIGNMENT_MODE_CENTER
                binding.stats.fabCradleMargin = dp2px(5).toFloat()
                binding.stats.fabCradleRoundedCornerRadius = dp2px(6).toFloat()
                binding.stats.cradleVerticalOffset = 0F
            }
        }

        (binding.stats.background as? MaterialShapeDrawable)?.let { barBackground ->
            val radius = dp2px(28).toFloat()
            val newShape = barBackground.shapeAppearanceModel
                .toBuilder()
                .setTopLeftCorner(CornerFamily.ROUNDED, radius)
                .setTopRightCorner(CornerFamily.ROUNDED, radius)
                .build()
            barBackground.shapeAppearanceModel = newShape
            barBackground.elevation = 0f
        }

        binding.fab.initProgress(binding.fabProgress)

        if (savedInstanceState == null) {
            currentNavId = R.id.nav_configuration
            displayFragmentWithId(currentNavId)
        } else {
            currentNavId = savedInstanceState.getInt(KEY_CURRENT_NAV_ID, R.id.nav_configuration)
        }

        onBackPressedDispatcher.addCallback {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            } else if (getActiveMainFragment() is ConfigurationFragment) {
                moveTaskToBack(true)
            } else {
                displayFragmentWithId(R.id.nav_configuration, reverseAnim = true)
            }
        }

        binding.fab.setOnClickListener {
            if (DataStore.serviceState.canStop) SagerNet.stopService() else connect.launch(null)
        }
        binding.stats.setOnClickListener { if (DataStore.serviceState.connected) binding.stats.testConnection() }
        binding.stats.setOnLongClickListener {
            displayFragmentWithId(R.id.nav_diversion)
            true
        }

        binding.stats.setNavigationOnClickListener {
            navMenuController.showMenu()
        }

        setContentView(binding.root)

        setupNavigationView()
        setupPermanentDrawer()
        setupNavigationRail()
        setupMainWindowInsets()
        setupStatsBarLayoutListener()
        applyAdaptiveShell(resources.configuration)
        updateCheckedNavItems(currentNavId)

        val lottieView: LottieAnimationView = binding.lottieWelcome

        if (DataStore.showWelcomeAnim) {
            lottieView.visibility = View.VISIBLE
            lottieView.playAnimation()

            lottieView.addAnimatorListener(object : android.animation.Animator.AnimatorListener {
                override fun onAnimationStart(animation: android.animation.Animator) {}

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    lottieView.animate()
                        .alpha(0f)
                        .setDuration(900)
                        .withEndAction {
                            lottieView.visibility = View.GONE
                            lottieView.alpha = 1f
                        }
                        .start()
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {}
                override fun onAnimationRepeat(animation: android.animation.Animator) {}
            })
        } else {
            lottieView.visibility = View.GONE
        }

        changeState(BaseService.State.Idle)
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = GroupInterfaceAdapter(this)

        if (intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        if (Build.VERSION.SDK_INT >= 33) {
            val checkPermission = ContextCompat.checkSelfPermission(this@MainActivity, POST_NOTIFICATIONS)
            if (checkPermission != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(POST_NOTIFICATIONS), 0
                )
            }
        }

        if (isPreview && !DataStore.hidePreviewDialog) {
            MaterialAlertDialogBuilder(this)
                .setTitle(BuildConfig.PRE_VERSION_NAME)
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(R.string.hide) { _, _ ->
                    DataStore.hidePreviewDialog = true
                }
                .showBlur()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CURRENT_NAV_ID, currentNavId)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::binding.isInitialized) {
            applyAdaptiveShell(newConfig)
        }
    }

    override fun isPersistentNavigationVisible(): Boolean =
        currentWidthClass != AdaptiveLayout.WindowWidthClass.COMPACT

    private fun applyAdaptiveShell(config: Configuration) {
        val newClass = AdaptiveLayout.windowWidthClass(config)
        currentWidthClass = newClass

        val showRail = newClass == AdaptiveLayout.WindowWidthClass.MEDIUM
        val showPermanentDrawer = newClass == AdaptiveLayout.WindowWidthClass.EXPANDED
        val isLarge = showRail || showPermanentDrawer

        binding.navRailContainer.isVisible = showRail
        binding.permanentDrawerContainer.isVisible = showPermanentDrawer
        binding.navDivider.isVisible = isLarge

        if (isLarge && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        }
        updateDrawerLockMode()
        updateStatsBarAppearance(isLarge)
        updateCheckedNavItems(currentNavId)

        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is ToolbarFragment) {
                fragment.syncNavigationIcon()
            }
        }
        ViewCompat.requestApplyInsets(binding.drawerLayout)
    }

    private fun setupStatsBarLayoutListener() {
        binding.coordinator.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                updateStatsBarAppearance(isPersistentNavigationVisible())
            }
        }
    }

    private var lastBottomInset: Int = 0

    private fun updateStatsBarAppearance(isLarge: Boolean) {
        val radius = dp2px(28).toFloat()
        val shapeBuilder = com.google.android.material.shape.ShapeAppearanceModel.builder()
            .setTopLeftCorner(CornerFamily.ROUNDED, radius)
            .setTopRightCorner(CornerFamily.ROUNDED, radius)
        if (isLarge) {
            shapeBuilder
                .setBottomLeftCorner(CornerFamily.ROUNDED, radius)
                .setBottomRightCorner(CornerFamily.ROUNDED, radius)
        } else {
            shapeBuilder
                .setBottomLeftCorner(CornerFamily.ROUNDED, 0f)
                .setBottomRightCorner(CornerFamily.ROUNDED, 0f)
        }
        val barBackground = MaterialShapeDrawable(shapeBuilder.build()).apply {
            fillColor = ColorStateList.valueOf(getColorAttr(R.attr.colorPrimary))
            elevation = 0f
        }
        binding.stats.backgroundTintList = null
        binding.stats.background = barBackground
        binding.stats.minimumHeight = 0
        binding.stats.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        binding.stats.clipToOutline = true

        val lp = binding.stats.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams ?: return
        val newWidth: Int
        val newGravity: Int
        val newLeft: Int
        val newRight: Int
        val newBottom: Int
        val newBottomPad: Int
        if (isLarge) {
            val containerWidth = binding.coordinator.width.takeIf { it > 0 }
                ?: dp2px(AdaptiveLayout.contentWidthDp(this))
            val sideMargin = dp2px(16)
            newWidth = (containerWidth - sideMargin * 2)
                .coerceAtMost(dp2px(AdaptiveLayout.STATS_BAR_MAX_WIDTH_DP))
                .coerceAtLeast(0)
            newGravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            newLeft = sideMargin
            newRight = sideMargin
            newBottom = lastBottomInset + dp2px(12)
            newBottomPad = 0
        } else {
            newWidth = ViewGroup.LayoutParams.MATCH_PARENT
            newGravity = Gravity.BOTTOM
            newLeft = 0
            newRight = 0
            newBottom = 0
            newBottomPad = lastBottomInset
        }
        if (binding.stats.paddingBottom != newBottomPad) {
            binding.stats.updatePadding(bottom = newBottomPad)
        }
        if (lp.width != newWidth || lp.gravity != newGravity ||
            lp.leftMargin != newLeft || lp.rightMargin != newRight || lp.bottomMargin != newBottom
        ) {
            lp.width = newWidth
            lp.gravity = newGravity
            lp.leftMargin = newLeft
            lp.rightMargin = newRight
            lp.bottomMargin = newBottom
            binding.stats.layoutParams = lp
        }
    }

    private fun setupMainWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutouts = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val safeLeft = maxOf(systemBars.left, cutouts.left)
            val safeRight = maxOf(systemBars.right, cutouts.right)
            val topInset = if (Build.VERSION.SDK_INT >= 35) {
                maxOf(systemBars.top, cutouts.top)
            } else {
                0
            }
            val bottomInset = systemBars.bottom
            lastBottomInset = bottomInset
            val isPersistent = isPersistentNavigationVisible()

            binding.navRailContainer.updatePadding(
                left = safeLeft,
                top = topInset,
                bottom = bottomInset,
            )
            binding.permanentDrawerContainer.updatePadding(
                left = safeLeft,
                top = topInset,
                bottom = bottomInset,
            )
            binding.coordinator.updatePadding(
                left = if (isPersistent) 0 else safeLeft,
                right = safeRight,
            )
            updateStatsBarAppearance(isPersistent)

            supportFragmentManager.fragments.forEach { fragment ->
                fragment.view?.findViewById<AppBarLayout>(R.id.appbar)?.updatePadding(top = topInset)
            }
            insets
        }
    }

    private fun updateDrawerLockMode() {
        if (::binding.isInitialized) {
            val lockMode = if (!isPersistentNavigationVisible() && DataStore.disableBottomSheetHome) {
                DrawerLayout.LOCK_MODE_UNLOCKED
            } else {
                DrawerLayout.LOCK_MODE_LOCKED_CLOSED
            }
            binding.drawerLayout.setDrawerLockMode(lockMode)
        }
    }

    fun refreshNavMenu(clashApi: Boolean) {
        if (::binding.isInitialized) {
            binding.navView.menu.findItem(R.id.nav_traffic)?.isVisible = clashApi
            binding.permanentNavView.menu.findItem(R.id.nav_traffic)?.isVisible = clashApi
            railItemViews[R.id.nav_traffic]?.isVisible = clashApi
        }
    }

    override fun showNavigationSheet() {
        if (::navMenuController.isInitialized) {
            navMenuController.showMenu()
        }
    }

    private fun setupNavigationView() {
        val navView = binding.navView

        refreshNavMenu(DataStore.enableClashAPI)

        applyFontToNavigation()

        val dimAlpha = if (Build.VERSION.SDK_INT >= 31) {
            77
        } else {
            153
        }
        val dimColor = android.graphics.Color.argb(dimAlpha, 0, 0, 0)
        binding.drawerLayout.setScrimColor(dimColor)

        if (Build.VERSION.SDK_INT >= 31) {
            binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                    super.onDrawerSlide(drawerView, slideOffset)

                    val radius = slideOffset * 30f

                    if (radius > 1f) {
                        binding.coordinator.setRenderEffect(
                            android.graphics.RenderEffect.createBlurEffect(
                                radius,
                                radius,
                                android.graphics.Shader.TileMode.CLAMP
                            )
                        )
                    } else {
                        binding.coordinator.setRenderEffect(null)
                    }
                }

                override fun onDrawerClosed(drawerView: View) {
                    super.onDrawerClosed(drawerView)
                    binding.coordinator.setRenderEffect(null)
                }
            })
        }

        navView.setNavigationItemSelectedListener { item ->
            displayFragmentWithId(item.itemId)
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            true
        }
    }

    private fun setupPermanentDrawer() {
        scalePermanentDrawerBanner()
        binding.permanentNavView.menu.let { menu ->
            val typeface = getCustomTypeface(this, DataStore.appFont)
            if (typeface !== Typeface.DEFAULT) {
                applyFontToMenu(menu, typeface)
            }
        }
        binding.permanentNavView.setNavigationItemSelectedListener { item ->
            displayFragmentWithId(item.itemId)
            true
        }
    }

    private fun scalePermanentDrawerBanner() {
        val bannerRoot = binding.permanentBannerNav.root
        bannerRoot.findViewById<ImageView>(R.id.miku_ui)?.updateLayoutParams {
            height = dp2px(52)
        }
        val heroCard = (bannerRoot as? ViewGroup)?.getChildAt(0) as? ViewGroup
        (heroCard?.getChildAt(0))?.updateLayoutParams {
            height = dp2px(124)
        }
        listOf(R.id.title, R.id.title2, R.id.title3).forEach { id ->
            bannerRoot.findViewById<TextView>(id)?.textSize = 22f
        }
        listOf(R.id.summary, R.id.summary2, R.id.summary3).forEach { id ->
            bannerRoot.findViewById<TextView>(id)?.textSize = 13f
        }
    }

    private fun setupNavigationRail() {
        val container = binding.navRailItems
        container.removeAllViews()
        railItemViews.clear()
        val menu = binding.navView.menu
        val typeface = getCustomTypeface(this, DataStore.appFont)

        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            val itemId = item.itemId
            val itemView = layoutInflater.inflate(R.layout.item_nav_rail, container, false)
            val iconView = itemView.findViewById<ImageView>(R.id.rail_icon)
            val labelView = itemView.findViewById<TextView>(R.id.rail_label)

            iconView.setImageDrawable(item.icon?.constantState?.newDrawable()?.mutate() ?: item.icon)
            labelView.text = item.title
            if (typeface !== Typeface.DEFAULT) {
                labelView.typeface = typeface
            }
            itemView.contentDescription = item.title
            TooltipCompat.setTooltipText(itemView, item.title)
            itemView.isVisible = item.isVisible
            itemView.setOnClickListener {
                displayFragmentWithId(itemId)
            }

            railItemViews[itemId] = itemView
            container.addView(itemView)
        }
        updateCheckedNavItems(currentNavId)
    }

    private fun updateCheckedNavItems(@IdRes id: Int) {
        binding.navView.setCheckedItem(id)
        binding.permanentNavView.setCheckedItem(id)

        val activeIconColor = getColorAttr(R.attr.colorOnSecondaryContainer)
        val inactiveIconColor = getColorAttr(R.attr.colorOnSurfaceVariant)
        val activeTextColor = getColorAttr(R.attr.colorOnSurface)
        val inactiveTextColor = getColorAttr(R.attr.colorOnSurfaceVariant)

        railItemViews.forEach { (itemId, view) ->
            val selected = itemId == id
            view.isSelected = selected
            val iconView = view.findViewById<ImageView>(R.id.rail_icon)
            val labelView = view.findViewById<TextView>(R.id.rail_label)
            ImageViewCompat.setImageTintList(
                iconView,
                ColorStateList.valueOf(if (selected) activeIconColor else inactiveIconColor),
            )
            labelView.setTextColor(if (selected) activeTextColor else inactiveTextColor)
            labelView.typeface = Typeface.create(
                getCustomTypeface(this, DataStore.appFont),
                if (selected) Typeface.BOLD else Typeface.NORMAL,
            )
        }
    }

    private fun applyFontToNavigation() {
        val typeface = getCustomTypeface(this, DataStore.appFont)
        if (typeface !== Typeface.DEFAULT) {
            applyFontToMenu(binding.navView.menu, typeface)
        }
    }

    private fun applyFontToMenu(menu: android.view.Menu, typeface: Typeface) {
        for (i in 0 until menu.size()) {
            val menuItem = menu.getItem(i)
            val subMenu = menuItem.subMenu
            applyFontToMenuItem(menuItem, typeface)
            if (subMenu != null && subMenu.size() > 0) {
                for (j in 0 until subMenu.size()) {
                    applyFontToMenuItem(subMenu.getItem(j), typeface)
                }
            }
        }
    }

    private fun applyFontToMenuItem(menuItem: MenuItem, typeface: Typeface) {
        val title = menuItem.title.toString()
        val spannableString = SpannableString(title)

        spannableString.setSpan(
            CustomTypefaceSpan(typeface),
            0,
            spannableString.length,
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        )
        menuItem.title = spannableString
    }

    fun showOriginalNavigationSheet() {
        val dialog = BottomSheetDialog(this)

        Theme.applyWindowBlur(dialog.window)

        val view = layoutInflater.inflate(R.layout.uwu_bottom_sheet_nav_menu, null)
        dialog.setContentView(view)

        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        AdaptiveLayout.applyBottomSheetMaxWidth(dialog)

        val bannerImageView = view.findViewById<ImageView>(R.id.img_banner_sheet)

        if (bannerImageView != null) {
            bannerImageView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            val bannerUriString = DataStore.configurationStore.getString("custom_sheet_banner_uri", null)
            val targetTag = if (bannerUriString.isNullOrBlank()) TAG_SHEET_DEFAULT else bannerUriString
            val currentTag = bannerImageView.tag
            if (currentTag != targetTag) {
                if (!bannerUriString.isNullOrBlank()) {
                    val bannerSavedUriString = Uri.parse(bannerUriString)
                    Glide.with(this)
                        .load(bannerSavedUriString)
                        .downsample(DownsampleStrategy.NONE)
                        .set(GifOptions.DECODE_FORMAT, DecodeFormat.PREFER_ARGB_8888)
                        .format(DecodeFormat.PREFER_ARGB_8888)
                        .override(Target.SIZE_ORIGINAL)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .skipMemoryCache(false)
                        .error(R.drawable.uwu_banner_image_about)
                        .into(bannerImageView)
                } else {
                    Glide.with(this).clear(bannerImageView)
                    bannerImageView.setImageResource(R.drawable.uwu_banner_image_about)
                }
                bannerImageView.tag = targetTag
            }
        }

        val particlesView = view.findViewById<View>(R.id.ParticlesView)
        if (particlesView != null) {
            if (DataStore.disableParticlesSheet) {
                particlesView.visibility = View.GONE
            } else {
                particlesView.visibility = View.VISIBLE
            }
        }

        val trafficMenu = view.findViewById<View>(R.id.nav_traffic)
        if (DataStore.enableClashAPI) {
            trafficMenu?.visibility = View.VISIBLE
        } else {
            trafficMenu?.visibility = View.GONE
        }

        fun setClick(@IdRes id: Int) {
            view.findViewById<View>(id)?.setOnClickListener {
                displayFragmentWithId(id)
                dialog.dismiss()
            }
        }

        setClick(R.id.nav_configuration)
        setClick(R.id.nav_group)
        setClick(R.id.nav_diversion)
        setClick(R.id.nav_route)
        setClick(R.id.nav_settings)
        setClick(R.id.nav_traffic)
        setClick(R.id.nav_tools)
        setClick(R.id.nav_theme)
        setClick(R.id.nav_logcat)
        setClick(R.id.nav_about)

        dialog.show()
    }

    private fun tagForNavId(@IdRes id: Int): String = "main_nav_$id"

    private fun navIdForFragment(fragment: Fragment): Int? = when (fragment) {
        is ConfigurationFragment -> R.id.nav_configuration
        is GroupFragment -> R.id.nav_group
        is DiversionFragment -> R.id.nav_diversion
        is RouteFragment -> R.id.nav_route
        is SettingsFragment -> R.id.nav_settings
        is WebviewFragment -> R.id.nav_traffic
        is ToolsFragment -> R.id.nav_tools
        is ThemeSettingsFragment -> R.id.nav_theme
        is LogcatFragment -> R.id.nav_logcat
        is AboutFragment -> R.id.nav_about
        else -> null
    }

    private fun createFragmentForNavId(@IdRes id: Int): ToolbarFragment? = when (id) {
        R.id.nav_configuration -> ConfigurationFragment()
        R.id.nav_group -> GroupFragment()
        R.id.nav_diversion -> DiversionFragment()
        R.id.nav_route -> RouteFragment()
        R.id.nav_settings -> SettingsFragment()
        R.id.nav_traffic -> WebviewFragment()
        R.id.nav_tools -> ToolsFragment()
        R.id.nav_theme -> ThemeSettingsFragment()
        R.id.nav_logcat -> LogcatFragment()
        R.id.nav_about -> AboutFragment()
        else -> null
    }

    private fun getActiveMainFragment(): Fragment? =
        supportFragmentManager.findFragmentByTag(tagForNavId(currentNavId))
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)

    private fun updateStatsBarForFragment(fragment: Fragment) {
        if (fragment is ConfigurationFragment) {
            binding.stats.allowShow = true
            binding.fab.show()
        } else if (!DataStore.showBottomBar) {
            binding.stats.allowShow = false
            binding.stats.performHide()
            binding.fab.hide()
        }
    }

    @SuppressLint("CommitTransaction")
    fun displayFragment(fragment: ToolbarFragment, reverseAnim: Boolean = false) {
        val navId = navIdForFragment(fragment)
        if (navId != null) {
            currentNavId = navId
            updateCheckedNavItems(navId)
        }
        updateStatsBarForFragment(fragment)

        val transaction = supportFragmentManager.beginTransaction()
        if (reverseAnim) {
            transaction.setCustomAnimations(R.anim.slide_in_left, R.anim.slide_out_right)
        } else {
            transaction.setCustomAnimations(R.anim.slide_in_right, R.anim.slide_out_left)
        }

        val tag = navId?.let { tagForNavId(it) }
        supportFragmentManager.fragments.forEach { existing ->
            if (existing.id == R.id.fragment_holder && existing !== fragment && !existing.isHidden) {
                transaction.hide(existing)
            }
        }
        if (tag != null) {
            transaction.replace(R.id.fragment_holder, fragment, tag)
        } else {
            transaction.replace(R.id.fragment_holder, fragment)
        }
        transaction.commitAllowingStateLoss()
        binding.drawerLayout.post { ViewCompat.requestApplyInsets(binding.drawerLayout) }
    }

    @SuppressLint("CommitTransaction")
    fun displayFragmentWithId(@IdRes id: Int, reverseAnim: Boolean = false): Boolean {
        val tag = tagForNavId(id)
        val existing = supportFragmentManager.findFragmentByTag(tag) as? ToolbarFragment
        val target = existing ?: createFragmentForNavId(id) ?: return false

        currentNavId = id
        updateCheckedNavItems(id)
        updateStatsBarForFragment(target)

        val transaction = supportFragmentManager.beginTransaction()
        if (reverseAnim) {
            transaction.setCustomAnimations(R.anim.slide_in_left, R.anim.slide_out_right)
        } else {
            transaction.setCustomAnimations(R.anim.slide_in_right, R.anim.slide_out_left)
        }

        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment.id == R.id.fragment_holder && fragment !== target && !fragment.isHidden) {
                transaction.hide(fragment)
            }
        }
        if (existing == null) {
            transaction.add(R.id.fragment_holder, target, tag)
        } else if (existing.isHidden) {
            transaction.show(existing)
        }
        transaction.commitAllowingStateLoss()
        binding.drawerLayout.post {
            target.syncNavigationIcon()
            ViewCompat.requestApplyInsets(binding.drawerLayout)
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        MessageStore.setCurrentActivity(this)
        if (DataStore.hideFromRecentApps) {
            applyHideFromRecentApps(DataStore.hideFromRecentApps)
        }
    }

    fun applyHideFromRecentApps(hide: Boolean) {
        try {
            val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val tasks = activityManager.appTasks
            if (tasks.isNotEmpty()) {
                val task = tasks[0]
                task.setExcludeFromRecents(hide)
            }
        } catch (e: Exception) {
            Logs.w("Failed to set excludeFromRecents: ${e.message}")
        }
    }

    companion object {
        const val EXTRA_OPEN_DIVERSION = "open_diversion"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_DIVERSION, false)) {
            displayFragmentWithId(R.id.nav_diversion)
            return
        }
        val uri = intent.data ?: return
        runOnDefaultDispatcher {
            if (uri.scheme == "sn" && uri.host == "subscription" || uri.scheme == "clash") {
                importSubscription(uri)
            } else {
                importProfile(uri)
            }
        }
    }

    fun urlTest(): Int {
        if (!DataStore.serviceState.connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    suspend fun importSubscription(uri: Uri) {
        val group: ProxyGroup
        val url = uri.getQueryParameter("url")
        if (!url.isNullOrBlank()) {
            group = ProxyGroup(type = GroupType.SUBSCRIPTION)
            val subscription = SubscriptionBean()
            group.subscription = subscription
            subscription.link = url
            group.name = uri.getQueryParameter("name")
        } else {
            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return
            try {
                group = KryoConverters.deserialize(
                    ProxyGroup().apply { export = true }, Util.zlibDecompress(Util.b64Decode(data))
                ).apply {
                    export = false
                }
            } catch (e: Exception) {
                onMainDispatcher {
                    alert(e.readableMessage).show()
                }
                return
            }
        }

        val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link
        ?: group.subscription?.token
        if (name.isNullOrBlank()) return

        group.name = group.name.takeIf { !it.isNullOrBlank() }
            ?: ("Subscription #" + System.currentTimeMillis())

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_group)
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, name))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showBlur()
        }
    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        GroupManager.createGroup(subscription)
        GroupUpdater.startUpdate(subscription, true)
    }

    suspend fun importProfile(uri: Uri) {
        val profile = try {
            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showBlur()
        }
    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()
        ProfileManager.createProfile(targetId, profile)
        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)
            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }
        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, profileName, pluginEntity.displayName
                )
            )
            .setPositiveButton(R.string.action_download) { _, _ ->
                showDownloadDialog(pluginEntity)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.action_learn_more) { _, _ ->
                launchCustomTab("https://matsuridayo.github.io/nb4a-plugin/")
            }
            .showBlur()
    }

    private fun showDownloadDialog(pluginEntry: PluginEntry) {
        var index = 0
        var playIndex = -1
        var fdroidIndex = -1

        val items = mutableListOf<String>()
        if (pluginEntry.downloadSource.playStore) {
            items.add(getString(R.string.install_from_play_store))
            playIndex = index++
        }
        if (pluginEntry.downloadSource.fdroid) {
            items.add(getString(R.string.install_from_fdroid))
            fdroidIndex = index++
        }

        items.add(getString(R.string.download))
        val downloadIndex = index

        MaterialAlertDialogBuilder(this).setTitle(pluginEntry.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    playIndex -> launchCustomTab("https://play.google.com/store/apps/details?id=${pluginEntry.packageName}")
                    fdroidIndex -> launchCustomTab("https://f-droid.org/packages/${pluginEntry.packageName}/")
                    downloadIndex -> launchCustomTab(pluginEntry.downloadSource.downloadLink)
                }
            }
            .showBlur()
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
    ) {
        DataStore.serviceState = state
        binding.fab.changeState(state, DataStore.serviceState, animate)
        binding.stats.changeState(state)
        if (msg != null) snackbar(getString(R.string.vpn_error, msg)).show()
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            if (binding.fab.isShown) {
                anchorView = binding.fab
            }
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg, true)
    }

    val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    override fun onServiceConnected(service: ISagerNetService) = changeState(
        try {
            BaseService.State.values()[service.state]
        } catch (_: RemoteException) {
            BaseService.State.Idle
        }
    )

    override fun onServiceDisconnected() = changeState(BaseService.State.Idle)
    override fun onBinderDied() {
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        binding.stats.updateSpeed(stats.txRateProxy, stats.rxRateProxy)
    }

    override fun cbTrafficUpdate(data: TrafficData) {
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(data)
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        val old = DataStore.selectedProxy
        DataStore.selectedProxy = id
        DataStore.currentProfile = id
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(old, true)
            ProfileManager.postUpdate(id, true)
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnUiThread {
            when (key) {
            	"disable_bottom_sheet_home" -> updateDrawerLockMode()
            	Key.ENABLE_CLASH_API -> refreshNavMenu(DataStore.enableClashAPI)
                Key.SERVICE_MODE -> onBinderDied()
                Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                    if (DataStore.serviceState.canStop) {
                        snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                            SagerNet.reloadService()
                        }.show()
                    }
                }
            }
        }
    }

    override fun onStart() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
    }

    override fun onStop() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        GroupManager.userInterface = null
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (super.onKeyDown(keyCode, event)) return true

        val fragment = getActiveMainFragment() as? ToolbarFragment
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }
}
