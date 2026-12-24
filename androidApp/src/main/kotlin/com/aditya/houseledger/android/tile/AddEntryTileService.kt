package com.aditya.houseledger.android.tile

import android.annotation.SuppressLint
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aditya.houseledger.android.MainActivity

/** The "Add entry" tile in Quick Settings. On a locked phone Android asks for the phone's unlock first. */
class AddEntryTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(::open) else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun open() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(MainActivity.addEntryPendingIntent(this))
        else startActivityAndCollapse(MainActivity.addEntryIntent(this))
    }
}
