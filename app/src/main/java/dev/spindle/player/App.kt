package dev.spindle.player

import android.content.Context

object App {
    @Volatile private var instance: Plex? = null
    fun plex(context: Context): Plex =
        instance ?: synchronized(this) { instance ?: Plex(context.applicationContext).also { instance = it } }
}
