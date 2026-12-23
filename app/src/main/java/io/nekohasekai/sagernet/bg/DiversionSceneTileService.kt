package io.nekohasekai.sagernet.bg

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.DiversionManager
import io.nekohasekai.sagernet.widget.DiversionAppWidgetProvider
import android.service.quicksettings.TileService as BaseTileService

@RequiresApi(24)
class DiversionSceneTileService : BaseTileService() {

    private val iconActive by lazy { Icon.createWithResource(this, R.drawable.ic_baseline_layers_24) }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        if (isLocked) {
            unlockAndRun(this::cycleScene)
        } else {
            cycleScene()
        }
    }

    private fun cycleScene() {
        val next = DiversionManager.nextSceneMode(DataStore.diversionSceneMode)
        DataStore.diversionSceneMode = next
        refreshTile()
        DiversionAppWidgetProvider.requestUpdate(this)
        if (DataStore.serviceState.connected) {
            SagerNet.reloadService()
        }
    }

    private fun refreshTile() {
        qsTile?.apply {
            val scene = DataStore.diversionSceneMode
            icon = iconActive
            label = getString(R.string.diversion_scene_tile_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = DiversionManager.sceneLabel(scene)
            } else {
                label = DiversionManager.sceneLabel(scene)
            }
            state = if (scene == DiversionManager.SCENE_BYPASS) {
                Tile.STATE_INACTIVE
            } else {
                Tile.STATE_ACTIVE
            }
            updateTile()
        }
    }
}
