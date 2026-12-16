package dev.spindle.player

import android.content.Context
import android.graphics.Typeface

/**
 * Screen fonts, all under the SIL Open Font License (see assets/fonts/OFL.txt).
 * The chosen one is saved and can be changed in Settings > Font.
 */
object Fonts {
    class Choice(val name: String, val file: String, val boldWeight: Int?, val regularWeight: Int?, val scale: Float)

    val choices = listOf(
        Choice("Pixelify", "PixelifySans.ttf", 700, 500, 1.0f),
        Choice("Chakra", "ChakraPetch-Bold.ttf", null, null, 0.95f),
        Choice("Jersey", "Jersey10-Regular.ttf", null, null, 1.3f),
        Choice("Grotesk", "SpaceGrotesk.ttf", 700, 500, 0.95f),
        Choice("Terminal", "VT323-Regular.ttf", null, null, 1.35f),
    )

    private val cache = HashMap<String, Typeface>()

    /**
     * A font the owner puts on the device themselves (not shipped with the app):
     * Android/data/dev.spindle.player/files/font.ttf or font.otf. Shown as "Custom".
     */
    fun customFile(ctx: Context): java.io.File? =
        listOf("font.ttf", "font.otf").map { java.io.File(ctx.getExternalFilesDir(null), it) }.firstOrNull { it.exists() }

    private val custom = Choice("Custom", "", null, null, 1.3f)

    private fun available(ctx: Context) = if (customFile(ctx) != null) choices + custom else choices

    fun current(ctx: Context): Choice {
        val n = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("font", null)
        return available(ctx).firstOrNull { it.name == n } ?: choices[0]
    }

    fun next(ctx: Context) {
        val list = available(ctx)
        val i = list.indexOf(current(ctx))
        ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("font", list[(i + 1) % list.size].name).apply()
    }

    private fun load(ctx: Context, c: Choice, weight: Int?): Typeface = if (c === custom) {
        try { Typeface.createFromFile(customFile(ctx)) } catch (e: Exception) { Typeface.DEFAULT_BOLD }
    } else cache.getOrPut("${c.file}/$weight") {
        try {
            val b = Typeface.Builder(ctx.assets, "fonts/${c.file}")
            if (weight != null) b.setFontVariationSettings("'wght' $weight")
            b.build()
        } catch (e: Exception) { Typeface.DEFAULT_BOLD }
    }

    fun bold(ctx: Context) = current(ctx).let { load(ctx, it, it.boldWeight) }
    fun regular(ctx: Context) = current(ctx).let { load(ctx, it, it.regularWeight) }
    fun scale(ctx: Context) = current(ctx).scale
}
