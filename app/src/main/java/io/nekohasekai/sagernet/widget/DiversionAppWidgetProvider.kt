package io.nekohasekai.sagernet.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.utils.DiversionClashApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DiversionAppWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH_WIDGET = "io.nekohasekai.sagernet.widget.ACTION_REFRESH_DIVERSION"
        const val ACTION_CYCLE_SCENE = "io.nekohasekai.sagernet.widget.ACTION_CYCLE_DIVERSION_SCENE"

        fun requestUpdate(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DiversionAppWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val intent = Intent(context, DiversionAppWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            context.sendBroadcast(intent)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH_WIDGET -> {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, DiversionAppWidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    updateAllAsync(context, mgr, ids)
                }
            }

            ACTION_CYCLE_SCENE -> {
                val next = DiversionManager.nextSceneMode(DataStore.diversionSceneMode)
                DataStore.diversionSceneMode = next
                if (DataStore.serviceState.connected) {
                    SagerNet.reloadService()
                }
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, DiversionAppWidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    updateAllAsync(context, mgr, ids)
                }
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateAllAsync(context, appWidgetManager, appWidgetIds)
    }

    private fun updateAllAsync(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
    ) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val connected = DataStore.serviceState.connected
                val scene = DataStore.diversionSceneMode
                val sceneLabel = DiversionManager.sceneLabel(scene)
                val snapshot = if (connected && DiversionClashApi.isAvailable()) {
                    DiversionClashApi.fetchSnapshot()
                } else null

                val strategies = DiversionManager.getEnabledStrategyGroups().take(3)
                val rows = mutableListOf<Triple<String, String, String>>()
                for (sg in strategies) {
                    val tag = sg.outboundTag()
                    val liveNow = snapshot?.proxies?.get(tag)?.now
                    val nodeLabel = if (!liveNow.isNullOrBlank()) {
                        snapshot.resolveDisplayLabel(liveNow, tag)
                    } else {
                        sg.selectedProxyName.ifBlank {
                            context.getString(R.string.diversion_hotswitch_offline)
                        }
                    }
                    val delay = if (!liveNow.isNullOrBlank()) snapshot.resolveDelay(liveNow) else -1
                    val delayStr = if (delay > 0) "${delay}ms" else ""
                    rows.add(Triple(sg.displayName(), nodeLabel, delayStr))
                }

                if (rows.isEmpty()) {
                    val rules = DiversionManager.getEnabledRules().filter { it.hasConditions() }.take(3)
                    for (r in rules) {
                        rows.add(Triple(r.displayName(), r.displayTarget(), ""))
                    }
                }

                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_DIVERSION, true)
                }
                val openPi = PendingIntent.getActivity(
                    context,
                    1001,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val refreshIntent = Intent(context, DiversionAppWidgetProvider::class.java).apply {
                    action = ACTION_REFRESH_WIDGET
                }
                val refreshPi = PendingIntent.getBroadcast(
                    context,
                    1002,
                    refreshIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val sceneIntent = Intent(context, DiversionAppWidgetProvider::class.java).apply {
                    action = ACTION_CYCLE_SCENE
                }
                val scenePi = PendingIntent.getBroadcast(
                    context,
                    1003,
                    sceneIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                for (appWidgetId in ids) {
                    val views = RemoteViews(context.packageName, R.layout.widget_diversion)
                    views.setTextViewText(
                        R.id.widget_status,
                        if (connected) context.getString(R.string.vpn_connected) else context.getString(R.string.not_connected)
                    )
                    views.setTextViewText(R.id.widget_scene_chip, sceneLabel)
                    views.setOnClickPendingIntent(R.id.widget_root, openPi)
                    views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPi)
                    views.setOnClickPendingIntent(R.id.widget_scene_chip, scenePi)

                    val rowIds = listOf(
                        Triple(R.id.widget_row_1, R.id.widget_row_1_title, R.id.widget_row_1_node),
                        Triple(R.id.widget_row_2, R.id.widget_row_2_title, R.id.widget_row_2_node),
                        Triple(R.id.widget_row_3, R.id.widget_row_3_title, R.id.widget_row_3_node),
                    )
                    val delayIds = listOf(
                        R.id.widget_row_1_delay,
                        R.id.widget_row_2_delay,
                        R.id.widget_row_3_delay,
                    )

                    if (rows.isEmpty()) {
                        views.setViewVisibility(R.id.widget_empty_hint, View.VISIBLE)
                        for (i in rowIds.indices) {
                            views.setViewVisibility(rowIds[i].first, View.GONE)
                        }
                    } else {
                        views.setViewVisibility(R.id.widget_empty_hint, View.GONE)
                        for (i in rowIds.indices) {
                            if (i < rows.size) {
                                val (title, node, delay) = rows[i]
                                views.setViewVisibility(rowIds[i].first, View.VISIBLE)
                                views.setTextViewText(rowIds[i].second, title)
                                views.setTextViewText(rowIds[i].third, node)
                                views.setTextViewText(delayIds[i], delay)
                                views.setViewVisibility(
                                    delayIds[i],
                                    if (delay.isNotEmpty()) View.VISIBLE else View.GONE
                                )
                            } else {
                                views.setViewVisibility(rowIds[i].first, View.GONE)
                            }
                        }
                    }
                    manager.updateAppWidget(appWidgetId, views)
                }
            } catch (_: Exception) {
            } finally {
                pendingResult.finish()
            }
        }
    }
}
