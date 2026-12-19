package com.johun.fst.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.johun.fst.App

/** 빠른 설정 타일: 누르면 라이브 모드(말하면 바로 실행) 시작·끝(잠금 화면이면 잠금 해제 후). 작업 중에 누르면 즉시 중단. */
class FstTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; label = "Full Self Touch"; updateTile() }
    }

    override fun onClick() {
        val go = {
            AgentService.start(this, mic = true)
            App.get(this).controller.startLive()
        }
        if (isLocked) unlockAndRun(go) else go()
    }
}
