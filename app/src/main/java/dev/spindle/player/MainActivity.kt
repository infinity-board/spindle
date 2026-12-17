package dev.spindle.player

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : Activity(), WheelView.Listener, android.hardware.SensorEventListener {
    private val scope = MainScope()
    private lateinit var plex: Plex
    private lateinit var screenView: ScreenView
    private lateinit var wheel: WheelView
    private lateinit var audio: AudioManager

    private val stack = ArrayDeque<Screen>()
    private var controller: MediaController? = null
    private val ui = Handler(Looper.getMainLooper())
    private var signInJob: Job? = null
    private var artKey: String? = null
    private var art: android.graphics.Bitmap? = null
    private var barLabel: String? = null
    private var barValue = 0f
    private var seekTarget = -1L
    private val clearBar = Runnable { barLabel = null; commitSeek(); refreshNow() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        plex = App.plex(this)
        audio = getSystemService(AUDIO_SERVICE) as AudioManager

        screenView = ScreenView(this).apply { onRowTapped = { i -> (current as? MenuScreen)?.let { it.sel = i; select() } } }
        wheel = WheelView(this).apply {
            listener = this@MainActivity
            style = getSharedPreferences("ui", MODE_PRIVATE).getString("style", "buttons") ?: "buttons"
        }
        screenView.textOnlyNow = wheel.style == "buttons"
        wheel.shading = getSharedPreferences("ui", MODE_PRIVATE).getFloat("shading", 0.3f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenView.BODY)
            addView(screenView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            // Keep clear of the status and navigation bars (Android 15 draws edge to edge).
            setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        start()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        scope.launch {
            val c = MediaController.Builder(this@MainActivity, token).buildAsync().await()
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refreshNow()
            })
            refreshNow()
            tick()
        }
    }

    override fun onStop() {
        ui.removeCallbacks(ticker)
        controller?.release(); controller = null
        super.onStop()
    }

    // ---- Tilt shading ------------------------------------------------------
    // Shadows follow gravity. Snapped to 16 directions and redrawn only when the
    // direction changes, so the e-ink screen isn't refreshing constantly.

    private val sensors by lazy { getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager }
    private val gravitySensor by lazy {
        // The raw accelerometer reacts faster than the fused (and smoothed) gravity sensor.
        sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
            ?: sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
    }
    private var tiltOn: Boolean
        get() = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("tilt", false)
        set(v) { getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("tilt", v).apply(); updateTilt() }
    private var gx = 0f; private var gy = 9.8f
    private var lastLx = 0f; private var lastLy = 1f

    private fun updateTilt() {
        sensors.unregisterListener(this)
        if (tiltOn && gravitySensor != null) {
            val ok = sensors.registerListener(this, gravitySensor, android.hardware.SensorManager.SENSOR_DELAY_GAME)
            android.util.Log.d("Spindle", "tilt sensor ${gravitySensor?.name} registered=$ok")
        }
        else wheel.setLight(0f, 1f)
    }

    override fun onResume() { super.onResume(); updateTilt() }
    override fun onPause() { sensors.unregisterListener(this); super.onPause() }

    override fun onSensorChanged(e: android.hardware.SensorEvent) {
        // Smooth, then turn device axes into screen direction (y grows downward).
        gx = gx * 0.4f + (-e.values[0]) * 0.6f
        gy = gy * 0.4f + (e.values[1]) * 0.6f
        val m = kotlin.math.hypot(gx, gy)
        if (m < 2f) return // lying flat: keep the last direction
        val ang = kotlin.math.atan2(gy, gx)
        val step = (Math.PI * 2 / 16).toFloat()
        val snapped = kotlin.math.round(ang / step) * step
        val nx = kotlin.math.cos(snapped); val ny = kotlin.math.sin(snapped)
        if (nx != lastLx || ny != lastLy) {
            lastLx = nx; lastLy = ny
            android.util.Log.d("Spindle", "tilt light direction %.2f,%.2f".format(nx, ny))
        }
        wheel.setLight(nx, ny)
    }

    override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    // ---- Navigation -------------------------------------------------------

    private val current get() = stack.lastOrNull()

    private fun push(s: Screen) { stack.addLast(s); show() }

    private fun back() {
        if (stack.size > 1) { stack.removeLast(); show() }
    }

    private fun replaceAll(s: Screen) { stack.clear(); push(s) }

    private fun show() {
        val s = current ?: return
        screenView.screen = s
        if (s is MenuScreen && s.loading && s.loader != null) {
            scope.launch {
                s.rows = try { s.loader.invoke() } catch (e: Exception) {
                    listOf(Row("Couldn't load this", "Retry") { s.loading = true; show() })
                }
                s.loading = false
                if (current === s) screenView.invalidate()
            }
        }
        refreshNow()
    }

    private fun select() {
        val m = current as? MenuScreen ?: return
        if (m.loading) return
        m.rows.getOrNull(m.sel)?.action?.invoke()
    }

    // ---- Sign-in ------------------------------------------------------------

    private fun start() {
        when {
            plex.isReady -> {
                replaceAll(mainMenu())
                scope.launch {
                    try {
                        plex.servers()
                        android.util.Log.i("Spindle", "current server '${plex.serverName}'; music libraries: " +
                            plex.allMusicSections().joinToString { "${it.second} [${it.first}]" } + "; hidden: ${plex.hiddenSections}")
                    } catch (_: Exception) { }
                }
            }
            plex.userToken != null -> chooseServer()
            else -> signIn()
        }
    }

    private fun signIn() {
        signInJob?.cancel()
        replaceAll(MessageScreen("Sign In", listOf("Getting a code from Plex…")))
        signInJob = scope.launch {
            try {
                val pin = plex.createPin()
                replaceAll(MessageScreen("Sign In", listOf("On your phone or computer, open", "plex.tv/link", "and enter this code:"), pin.code))
                while (isActive) {
                    delay(2500)
                    val t = plex.checkPin(pin) ?: continue
                    plex.userToken = t
                    chooseServer()
                    break
                }
            } catch (e: Exception) {
                replaceAll(MenuScreen("Sign In", listOf(Row("Couldn't reach Plex", "Retry") { signIn() })).also { it.loading = false })
            }
        }
    }

    private fun chooseServer() {
        replaceAll(MenuScreen("Choose Server", loader = {
            val servers = plex.servers()
            if (servers.size == 1) {
                scope.launch { connectTo(servers[0]) }
            }
            servers.map { s -> Row(s.name, if (s.owned) "" else "shared") { scope.launch { connectTo(s) } } } +
                Row("Sign Out") { plex.signOut(); signIn() }
        }))
    }

    private suspend fun connectTo(s: PlexServer) {
        push(MessageScreen(s.name, listOf("Connecting…")))
        if (plex.connect(s)) replaceAll(mainMenu())
        else {
            back()
            push(MenuScreen(s.name, listOf(Row("Server didn't answer", "Back") { back() })).also { it.loading = false })
        }
    }

    // ---- Menus --------------------------------------------------------------

    private fun mainMenu() = MenuScreen(ScreenView.CLOCK, listOf(
        Row("Music", arrow = true) { push(musicMenu()) },
        Row("Shuffle Songs") { shuffleAll() },
        Row("Now Playing", arrow = true) { push(NowPlayingScreen()) },
        Row("Settings", arrow = true) { push(settingsMenu()) },
    )).also { it.loading = false }

    private fun musicMenu() = MenuScreen("Music", listOf(
        Row("Playlists", arrow = true) { push(MenuScreen("Playlists", loader = { plex.playlists().map { p ->
            Row(p.title, arrow = true) { push(trackMenu(p.title) { plex.playlistItems(p.ratingKey) }) } } })) },
        Row("Artists", arrow = true) { push(MenuScreen("Artists", loader = { plex.artists().map { a ->
            Row(a.title, arrow = true) { push(artistMenu(a)) } } })) },
        Row("Albums", arrow = true) { push(MenuScreen("Albums", loader = { plex.albums().map { a ->
            Row(a.title, arrow = true) { push(trackMenu(a.title) { plex.children(a.ratingKey) }) } } })) },
        Row("Songs", arrow = true) { push(trackMenu("Songs") { plex.songs() }) },
    )).also { it.loading = false }

    private fun artistMenu(a: PlexItem) = MenuScreen(a.title, loader = {
        listOf(Row("All Songs", arrow = true) { push(trackMenu(a.title) { plex.artistTracks(a.ratingKey) }) }) +
            plex.children(a.ratingKey).map { al -> Row(al.title, arrow = true) { push(trackMenu(al.title) { plex.children(al.ratingKey) }) } }
    })

    private fun trackMenu(title: String, load: suspend () -> List<PlexItem>) = MenuScreen(title, loader = {
        val tracks = load().filter { it.partKey != null }
        tracks.mapIndexed { i, t -> Row(t.title, duration(t.durationMs)) { play(tracks, i) } }
    })

    private fun settingsMenu(): MenuScreen {
        val m = MenuScreen("Settings")
        m.loading = false
        fun build() {
            val c = controller
            m.rows = listOf(
                Row("Shuffle", if (c?.shuffleModeEnabled == true) "On" else "Off") {
                    c?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }; build(); screenView.invalidate()
                },
                Row("Repeat", when (c?.repeatMode) { Player.REPEAT_MODE_ALL -> "All"; Player.REPEAT_MODE_ONE -> "One"; else -> "Off" }) {
                    c?.let { it.repeatMode = (it.repeatMode + 1) % 3 }; build(); screenView.invalidate()
                },
                Row("Wheel", if (wheel.style == "buttons") "3rd Gen" else "1st/2nd Gen") {
                    wheel.style = if (wheel.style == "buttons") "ring" else "buttons"
                    getSharedPreferences("ui", MODE_PRIVATE).edit().putString("style", wheel.style).apply()
                    screenView.textOnlyNow = wheel.style == "buttons"
                    build(); screenView.invalidate()
                },
                Row("Clicks", Clicker.level(this)) { Clicker.nextLevel(this); build(); screenView.invalidate() },
                Row("Click Sound", if (Clicker.sound(this)) "On" else "Off") { Clicker.toggleSound(this); build(); screenView.invalidate() },
                Row("Shading", "${(wheel.shading * 100).toInt()}%") {
                    val steps = listOf(0.1f, 0.2f, 0.3f, 0.45f, 0.65f, 1f)
                    wheel.shading = steps[(steps.indexOfFirst { it >= wheel.shading - 0.01f } + 1) % steps.size]
                    getSharedPreferences("ui", MODE_PRIVATE).edit().putFloat("shading", wheel.shading).apply()
                    build(); screenView.invalidate()
                },
                Row("Tilt Shading", if (gravitySensor == null) "n/a" else if (tiltOn) "On" else "Off") {
                    if (gravitySensor != null) tiltOn = !tiltOn
                    build(); screenView.invalidate()
                },
                Row("Font", Fonts.current(this).name) {
                    Fonts.next(this); screenView.applyFonts(); wheel.applyFonts(); build(); screenView.invalidate()
                },
                Row("Libraries", arrow = true) { push(librariesMenu()) },
                Row("Server", plex.serverName ?: "") { chooseServer() },
                Row("Sign Out") { controller?.stop(); controller?.clearMediaItems(); plex.signOut(); signIn() },
                Row("About", "0.18") { },
            )
        }
        build()
        return m
    }

    /** Turn individual music libraries on or off, e.g. to hide an audiobook library. */
    private fun librariesMenu(): MenuScreen {
        val m = MenuScreen("Libraries").also { it.loading = true }
        fun build(secs: List<Pair<String, String>>) {
            val hidden = plex.hiddenSections
            m.rows = secs.map { (key, name) ->
                Row(name, if (key in hidden) "Off" else "On") {
                    val h = plex.hiddenSections.toMutableSet()
                    if (key in h) h.remove(key) else if (secs.size - h.size > 1) h.add(key)
                    plex.hiddenSections = h
                    build(secs); screenView.invalidate()
                }
            }
        }
        scope.launch {
            try { build(plex.allMusicSections()) } catch (e: Exception) { m.rows = listOf(Row("Couldn't load libraries") {}) }
            m.loading = false
            screenView.invalidate()
        }
        return m
    }

    private fun duration(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

    // ---- Playback -----------------------------------------------------------

    private fun play(tracks: List<PlexItem>, index: Int) {
        val c = controller ?: return
        val items = tracks.map { t ->
            MediaItem.Builder()
                .setMediaId(t.ratingKey)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(plex.streamUrl(t))).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.title).setArtist(t.subtitle).setAlbumTitle(t.album)
                        .setArtworkUri(plex.artUrl(t.thumb, 600)?.let(Uri::parse))
                        .setExtras(Bundle().apply { putString("thumb", t.thumb) })
                        .build()
                )
                .build()
        }
        c.setMediaItems(items, index, 0)
        c.prepare(); c.play()
        push(NowPlayingScreen())
    }

    private fun shuffleAll() {
        push(MessageScreen("Shuffle Songs", listOf("Picking songs…")))
        scope.launch {
            try {
                val songs = plex.randomSongs()
                back()
                if (songs.isNotEmpty()) play(songs, 0)
            } catch (e: Exception) {
                back()
            }
        }
    }

    private fun refreshNow() {
        val c = controller
        screenView.playing = c?.isPlaying == true
        if (c == null || c.mediaItemCount == 0) { screenView.now = NowInfo(); return }
        val md = c.mediaMetadata
        val thumb = c.currentMediaItem?.mediaMetadata?.extras?.getString("thumb")
        if (thumb != artKey) {
            artKey = thumb; art = null
            plex.artUrl(thumb, 500)?.let { url -> scope.launch { val b = plex.bitmap(url); if (artKey == thumb) { art = b; refreshNow() } } }
        }
        screenView.now = NowInfo(
            counter = "${c.currentMediaItemIndex + 1} of ${c.mediaItemCount}",
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            album = md.albumTitle?.toString() ?: "",
            art = art,
            positionMs = if (seekTarget >= 0) seekTarget else c.currentPosition,
            durationMs = c.duration.coerceAtLeast(0),
            barLabel = barLabel,
            barValue = barValue,
        )
        screenView.invalidate()
    }

    // E-ink friendly: only redraw the clock every 2 s, and only on the now-playing page.
    private val ticker = object : Runnable {
        override fun run() {
            if (current is NowPlayingScreen && controller?.isPlaying == true) refreshNow()
            ui.postDelayed(this, 2000)
        }
    }
    private fun tick() { ui.removeCallbacks(ticker); ui.postDelayed(ticker, 2000) }

    private fun commitSeek() {
        if (seekTarget >= 0) { controller?.seekTo(seekTarget); seekTarget = -1 }
    }

    // ---- Wheel ----------------------------------------------------------------

    override fun onStep(delta: Int) {
        when (val s = current) {
            is MenuScreen -> {
                if (s.loading || s.rows.isEmpty()) return
                val n = (s.sel + delta).coerceIn(0, s.rows.size - 1)
                if (n != s.sel) { s.sel = n; screenView.invalidate() }
            }
            is NowPlayingScreen -> {
                val c = controller ?: return
                if (s.wheelMode == "volume") {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val v = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + if (delta > 0) 1 else -1).coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                    barLabel = "Volume"; barValue = v.toFloat() / max
                } else {
                    val dur = c.duration.coerceAtLeast(1)
                    val base = if (seekTarget >= 0) seekTarget else c.currentPosition
                    seekTarget = (base + delta * 5000L).coerceIn(0, dur - 500)
                    barLabel = "Seek"; barValue = seekTarget.toFloat() / dur
                }
                ui.removeCallbacks(clearBar); ui.postDelayed(clearBar, 1500)
                refreshNow()
            }
            else -> {}
        }
    }

    override fun onCenter() {
        when (val s = current) {
            is MenuScreen -> select()
            is NowPlayingScreen -> { s.wheelMode = if (s.wheelMode == "volume") "seek" else "volume"; refreshNow() }
            else -> {}
        }
    }

    override fun onMenu() {
        if (current is MessageScreen && plex.userToken == null) return
        signInJob?.takeIf { it.isActive && plex.userToken == null }?.cancel()
        back()
    }

    override fun onPrev() { controller?.seekToPrevious() }
    override fun onNext() { controller?.seekToNext() }
    override fun onPlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    // Volume keys move through lists; on Now Playing they change the volume as usual.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (current is MenuScreen && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            onStep(if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) back() else @Suppress("DEPRECATION") super.onBackPressed()
    }
}
