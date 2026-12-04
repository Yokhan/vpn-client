package io.nekohasekai.sagernet.bg

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import android.service.quicksettings.TileService as BaseTileService

@RequiresApi(24)
class TileService : BaseTileService(), SagerConnection.Callback {
    private val iconIdle by lazy { Icon.createWithResource(this, R.drawable.ic_service_idle) }
    private val iconBusy by lazy { Icon.createWithResource(this, R.drawable.ic_service_busy) }
    private val iconConnected by lazy {
        Icon.createWithResource(this, R.drawable.ic_service_active)
    }
    private var tapPending = false

    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_TILE)
    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) =
        updateTile(state, profileName)

    override fun onServiceConnected(service: ISagerNetService) {
        val serviceState = BaseService.State.values().getOrElse(service.state) { BaseService.State.Stopped }
        val shouldTriggerTap = tapPending
        tapPending = false
        updateTile(serviceState, service.profileName)
        if (shouldTriggerTap) {
            onClick()
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        runOnDefaultDispatcher {
            val profile = SagerDatabase.proxyDao.getById(id) ?: return@runOnDefaultDispatcher
            runOnMainDispatcher {
                updateTile(BaseService.State.Connected, profile.displayName())
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        connection.connect(this, this)
    }

    override fun onStopListening() {
        tapPending = false
        connection.disconnect(this)
        super.onStopListening()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(this::toggle) else toggle()
    }

    private fun updateTilePending() {
        qsTile?.apply {
            icon = iconBusy
            state = Tile.STATE_UNAVAILABLE
            label = getString(R.string.app_name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = getString(R.string.dashboard_state_connecting)
            }
            updateTile()
        }
    }

    private fun updateTile(serviceState: BaseService.State, profileName: String?) {
        if (tapPending) {
            updateTilePending()
            return
        }
        qsTile?.apply {
            label = null
            when (serviceState) {
                BaseService.State.Idle,
                BaseService.State.Stopped,
                -> {
                    icon = iconIdle
                    state = Tile.STATE_INACTIVE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = null
                    }
                }

                BaseService.State.Connecting -> {
                    icon = iconBusy
                    state = Tile.STATE_ACTIVE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = getString(R.string.dashboard_state_connecting)
                    }
                }

                BaseService.State.Connected -> {
                    icon = iconConnected
                    label = profileName
                    state = Tile.STATE_ACTIVE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = null
                    }
                }

                BaseService.State.Stopping -> {
                    icon = iconBusy
                    state = Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = null
                    }
                }
            }
            label = label ?: getString(R.string.app_name)
            updateTile()
        }
    }

    private fun toggle() {
        val service = connection.service
        if (service == null) {
            tapPending = true
            updateTilePending()
            connection.connect(this, this)
            return
        }
        val state = BaseService.State.values().getOrElse(service.state) { BaseService.State.Stopped }
        when {
            state.canStop -> SagerNet.stopServiceAsync()
            state == BaseService.State.Stopped || state == BaseService.State.Idle -> SagerNet.startServiceAsync()
        }
    }
}
