package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomappbar.BottomAppBar
import com.neko.marquee.text.AutoMarqueeTextView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class StatsBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.bottomAppBarStyle,
) : BottomAppBar(context, attrs, defStyleAttr) {
    private lateinit var statsContentPhone: View
    private lateinit var statsPhoneSpeedGroup: View
    private lateinit var statsContentTablet: View
    private lateinit var centerSpacer: View
    private lateinit var endSpacer: View
    private lateinit var tabletSpeedZone: View
    private lateinit var statusText: AutoMarqueeTextView
    private lateinit var statusTextTablet: AutoMarqueeTextView
    private lateinit var ipStatusText: AutoMarqueeTextView
    private lateinit var ipStatusTextTablet: AutoMarqueeTextView
    private lateinit var txText: TextView
    private lateinit var rxText: TextView
    private lateinit var txTextTablet: TextView
    private lateinit var rxTextTablet: TextView
    private lateinit var behavior: YourBehavior

    var allowShow = true

    override fun getBehavior(): YourBehavior {
        if (!this::behavior.isInitialized) behavior = YourBehavior { allowShow }
        return behavior
    }

    class YourBehavior(val getAllowShow: () -> Boolean) : Behavior() {
        override fun onNestedScroll(
            coordinatorLayout: CoordinatorLayout, child: BottomAppBar, target: View,
            dxConsumed: Int, dyConsumed: Int, dxUnconsumed: Int, dyUnconsumed: Int,
            type: Int, consumed: IntArray,
        ) {
            super.onNestedScroll(
                coordinatorLayout,
                child,
                target,
                dxConsumed,
                dyConsumed + dyUnconsumed,
                dxUnconsumed,
                0,
                type,
                consumed
            )
        }

        override fun slideUp(child: BottomAppBar) {
            if (!getAllowShow()) return
            super.slideUp(child)
        }

        override fun slideDown(child: BottomAppBar) {
            if (!getAllowShow()) return
            super.slideDown(child)
        }
    }

    private fun ensureViewsBound(): Boolean {
        if (::statusText.isInitialized) return true
        val status = findViewById<AutoMarqueeTextView>(R.id.status) ?: return false
        statusText = status
        statusTextTablet = findViewById(R.id.status_tablet)
        ipStatusText = findViewById(R.id.ip_status)
        ipStatusTextTablet = findViewById(R.id.ip_status_tablet)
        txText = findViewById(R.id.tx)
        rxText = findViewById(R.id.rx)
        txTextTablet = findViewById(R.id.tx_tablet)
        rxTextTablet = findViewById(R.id.rx_tablet)
        statsContentPhone = findViewById(R.id.stats_content_phone)
        statsPhoneSpeedGroup = findViewById(R.id.stats_phone_speed_group)
        statsContentTablet = findViewById(R.id.stats_content_tablet)
        centerSpacer = findViewById(R.id.stats_tablet_center_spacer)
        endSpacer = findViewById(R.id.stats_tablet_end_spacer)
        tabletSpeedZone = findViewById(R.id.stats_tablet_speed_zone)
        return true
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        ensureViewsBound()
    }

    override fun setOnClickListener(l: OnClickListener?) {
        ensureViewsBound()
        super.setOnClickListener(l)
    }

    fun configureLayout(isLarge: Boolean, fabStyle: Int) {
        if (!ensureViewsBound()) return
        statsContentPhone.isVisible = !isLarge
        statsContentTablet.isVisible = isLarge
        if (isLarge) {
            val isEnd = fabStyle == FabStyle.End
            centerSpacer.isVisible = !isEnd
            endSpacer.isVisible = isEnd
            tabletSpeedZone.updateLayoutParams<LinearLayout.LayoutParams> {
                if (isEnd) {
                    width = ViewGroup.LayoutParams.WRAP_CONTENT
                    weight = 0f
                    marginStart = dp2px(16)
                } else {
                    width = 0
                    weight = 1f
                    marginStart = 0
                }
            }
        } else {
            val rightPad = if (fabStyle == FabStyle.End) dp2px(104) else dp2px(92)
            statsPhoneSpeedGroup.updatePadding(right = rightPad)
        }
    }

    private fun setStatus(text: CharSequence) {
        if (!ensureViewsBound()) return
        statusText.text = text
        statusTextTablet.text = text
        TooltipCompat.setTooltipText(this, text)
    }

    private fun setIpStatus(text: CharSequence?, visible: Boolean) {
        if (!ensureViewsBound()) return
        val value = text ?: ""
        ipStatusText.text = value
        ipStatusTextTablet.text = value
        ipStatusText.visibility = if (visible) View.VISIBLE else View.GONE
        ipStatusTextTablet.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun buildConnectedStatusText(): CharSequence {
        val baseStatus = context.getString(R.string.vpn_connected)
        val activeDiversions = runCatching {
            io.nekohasekai.sagernet.database.DiversionManager.activeDiversionCount()
        }.getOrDefault(0)
        return if (activeDiversions > 0) {
            context.getString(R.string.diversion_stats_active, baseStatus, activeDiversions)
        } else {
            baseStatus
        }
    }

    fun changeState(state: BaseService.State) {
        val activity = context.findLifecycleOwner() ?: return
        activity.lifecycleScope.launch(Dispatchers.Main) {
            delay(100L)
            when (state) {
                BaseService.State.Connected -> {
                    val canShow = (context.findActivity() as? MainActivity)?.shouldShowStatsBar() ?: true
                    hideOnScroll = canShow
                    allowShow = canShow
                    if (canShow) {
                        performShow()
                    } else {
                        performHide()
                    }
                    setStatus(buildConnectedStatusText())
                    setIpStatus(null, false)
                }

                else -> {
                    hideOnScroll = false
                    allowShow = false
                    performHide()
                    updateSpeed(0, 0)
                    setIpStatus(null, false)
                    setStatus(
                        context.getText(
                            when (state) {
                                BaseService.State.Connecting -> R.string.connecting
                                BaseService.State.Stopping -> R.string.stopping
                                else -> R.string.not_connected
                            }
                        )
                    )
                }
            }
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSpeed(txRate: Long, rxRate: Long) {
        if (!ensureViewsBound()) return
        val txFormatted = "▲  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, txRate)
            )
        }"
        val rxFormatted = "▼  ${
            context.getString(
                R.string.speed, Formatter.formatFileSize(context, rxRate)
            )
        }"
        txText.text = txFormatted
        rxText.text = rxFormatted
        txTextTablet.text = txFormatted
        rxTextTablet.text = rxFormatted
    }

    private fun getFlagEmoji(countryCode: String): String {
        try {
            if (countryCode.length != 2) {
                return "❓"
            }
            val firstLetter = Character.codePointAt(countryCode.uppercase(), 0) - 0x41 + 0x1F1E6
            val secondLetter = Character.codePointAt(countryCode.uppercase(), 1) - 0x41 + 0x1F1E6
            return String(Character.toChars(firstLetter)) + String(Character.toChars(secondLetter))
        } catch (e: Exception) {
            return "❓"
        }
    }

    private suspend fun getPublicIpInfo(): String {
        return withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                val url = URL("https://speed.cloudflare.com/cdn-cgi/trace")
                connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Safari/537.36")

                val response = connection.inputStream.bufferedReader().use { it.readText() }

                var ip = ""
                var countryCode = ""

                response.lines().forEach { line ->
                    if (line.startsWith("ip=")) {
                        ip = line.substringAfter("ip=")
                    } else if (line.startsWith("loc=")) {
                        countryCode = line.substringAfter("loc=")
                    }
                }

                if (ip.isNotEmpty()) {
                    val flag = getFlagEmoji(countryCode)
                    "IP: $ip ($flag $countryCode)"
                } else {
                    context.getString(R.string.ip_info_failed)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                context.getString(R.string.ip_info_failed)
            } finally {
                connection?.disconnect()
            }
        }
    }

    fun testConnection() {
        val activity = context.findActivity() as? MainActivity ?: return
        isEnabled = false
        setStatus(app.getText(R.string.connection_test_testing))
        setIpStatus(null, false)

        runOnDefaultDispatcher {
            try {
                val elapsed = activity.urlTest()
                val latencyResult = app.getString(
                    if (DataStore.connectionTestURL.startsWith("https://")) {
                        R.string.connection_test_available
                    } else {
                        R.string.connection_test_available_http
                    }, elapsed
                )

                onMainDispatcher {
                    isEnabled = true
                    if (!DataStore.serviceState.connected) return@onMainDispatcher
                    setStatus(latencyResult)

                    if (DataStore.connectionTestWithIp) {
                        activity.lifecycleScope.launch {
                            val ipInfo = getPublicIpInfo()
                            if (!DataStore.serviceState.connected) return@launch

                            if (DataStore.showIpInTwoLine) {
                                setIpStatus(ipInfo, true)
                            } else {
                                setStatus("$latencyResult • $ipInfo")
                                setIpStatus(null, false)
                            }
                        }
                    }
                }

            } catch (e: Exception) {
                Logs.w(e.toString())
                onMainDispatcher {
                    isEnabled = true
                    setStatus(
                        if (DataStore.serviceState.connected) {
                            buildConnectedStatusText()
                        } else {
                            app.getText(R.string.not_connected)
                        }
                    )
                    setIpStatus(null, false)
                    activity.snackbar(
                        app.getString(
                            R.string.connection_test_error, e.readableMessage
                        )
                    ).show()
                }
            }
        }
    }

    fun syncSecondaryVisibility() {
        val isConnected = DataStore.serviceState == BaseService.State.Connected
        if (isConnected && DataStore.showBottomBar) {
            allowShow = true
            performShow()
        } else {
            allowShow = false
            performHide()
        }
    }

    fun handleSecondaryScroll(dy: Int) {
        val isConnected = DataStore.serviceState == BaseService.State.Connected
        if (isConnected && DataStore.showBottomBar) {
            allowShow = true
            if (dy > 6) performHide()
            else if (dy < -6) performShow()
        } else {
            allowShow = false
            performHide()
        }
    }
}

fun Fragment.bindSecondaryStatsBar(recyclerView: RecyclerView, syncInitial: Boolean = true) {
    val bottomAppBar = activity?.findViewById<StatsBar>(R.id.stats) ?: return
    if (syncInitial) {
        bottomAppBar.syncSecondaryVisibility()
    }
    ViewCompat.setNestedScrollingEnabled(recyclerView, true)
    val listener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
            bottomAppBar.handleSecondaryScroll(dy)
        }
    }
    recyclerView.addOnScrollListener(listener)
    viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            recyclerView.removeOnScrollListener(listener)
        }
    })
}

fun Fragment.bindSecondaryStatsBar(scrollView: NestedScrollView, syncInitial: Boolean = true) {
    val bottomAppBar = activity?.findViewById<StatsBar>(R.id.stats) ?: return
    if (syncInitial) {
        bottomAppBar.syncSecondaryVisibility()
    }
    ViewCompat.setNestedScrollingEnabled(scrollView, true)
    scrollView.setOnScrollChangeListener(
        NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            bottomAppBar.handleSecondaryScroll(scrollY - oldScrollY)
        }
    )
    viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            scrollView.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
        }
    })
}
