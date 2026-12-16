package dev.spindle.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Renders the player at the Palma's screen size to PNGs, so the look can be checked without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h824dp-xhdpi")
class PreviewTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val out = File(System.getProperty("previewDir") ?: "build/previews").apply { mkdirs() }

    private fun render(name: String, style: String, light: Pair<Float, Float> = 0f to 1f, setup: (ScreenView) -> Unit) {
        val screen = ScreenView(ctx)
        val wheel = WheelView(ctx).apply { this.style = style }
        val statusBar = 24 * ctx.resources.displayMetrics.density
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenView.BODY)
            setPadding(0, statusBar.toInt(), 0, 0)
            addView(screen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setup(screen)
        val w = 824; val h = 1648
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        wheel.setLight(light.first, light.second)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        root.draw(c)
        // Mock status bar strip, like the Palma's.
        val p = android.graphics.Paint().apply { color = Color.BLACK; textSize = 26f }
        c.drawText("20:51", 24f, statusBar * 0.7f, p)
        FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun menu() = MenuScreen(ScreenView.CLOCK, listOf(
        Row("Music", arrow = true) {}, Row("Shuffle Songs") {}, Row("Now Playing", arrow = true) {}, Row("Settings", arrow = true) {},
    )).also { it.loading = false }

    @Test fun previews() {
        render("1-menu-keys", "buttons") { it.screen = menu() }
        render("2-now-playing-keys", "buttons") {
            it.textOnlyNow = true; it.playing = true
            it.screen = NowPlayingScreen()
            it.now = NowInfo("5 of 212", "Song Title Goes Here", "Artist Name", "Album Name", null, 95_000, 263_000)
        }
        render("3-artists-keys", "buttons") {
            it.screen = MenuScreen("Artists", listOf("Air", "Beach House", "Bon Iver", "Boards of Canada", "Caribou", "Daft Punk", "Elbow", "Feist", "Grizzly Bear", "Hot Chip")
                .map { n -> Row(n, arrow = true) {} }).also { m -> m.loading = false; m.sel = 2 }
        }
        render("4-menu-ring", "ring") { it.screen = menu() }
        render("8-tilt-left-keys", "buttons", -0.71f to 0.71f) { it.screen = menu() }
        render("9-tilt-left-ring", "ring", -0.71f to 0.71f) { it.screen = menu() }
        // Optional: preview a custom font (never bundled). Set SPINDLE_PREVIEW_FONT=/path/to/font.otf
        val own = System.getenv("SPINDLE_PREVIEW_FONT")?.let { File(it) }
        if (own != null && own.exists()) {
            own.copyTo(File(ctx.getExternalFilesDir(null), "font.otf"), overwrite = true)
            ctx.getSharedPreferences("ui", 0).edit().putString("font", "Custom").commit()
            render("5-menu-custom", "buttons") { it.screen = menu() }
            render("6-now-playing-custom", "buttons") {
                it.textOnlyNow = true; it.playing = true
                it.screen = NowPlayingScreen()
                it.now = NowInfo("4 of 514", "Pursuit of Happiness", "Kid Cudi", "Man on the Moon", null, 277_000, 373_000)
            }
            render("7-artists-custom", "buttons") {
                it.screen = MenuScreen("Artists", listOf("Air", "Beach House", "Bon Iver", "Boards of Canada", "Caribou", "Daft Punk", "Elbow")
                    .map { n -> Row(n, arrow = true) {} }).also { m -> m.loading = false; m.sel = 2 }
            }
        }
    }
}
