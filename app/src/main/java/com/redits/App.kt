package com.redits

import android.app.Application
import com.redits.caption.Fonts
import com.redits.data.Store
import com.redits.ml.Models
import com.redits.music.SongPlayer
import com.redits.music.Videos
import com.redits.work.Jobs
import com.redits.work.Updates

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Fonts.init(this)
        Jobs.init(this)
        SongPlayer.init(this)
        Models.refresh()
        Videos.tidy(this)
        Updates.tidy()
    }
}
