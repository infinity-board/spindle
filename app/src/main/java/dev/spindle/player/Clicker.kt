package dev.spindle.player

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Wheel feedback: a short, strong buzz per step and a slightly longer one per
 * press, plus an optional tiny click sound. Settings > Clicks / Click Sound.
 */
class Clicker(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31)
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)

    private val pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val clickId: Int = pool.load(clickFile(context).path, 1)

    companion object {
        val levels = listOf("Strong", "Light", "Off")
        fun level(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("clicks", "Strong") ?: "Strong"
        fun nextLevel(ctx: Context) {
            val p = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
            p.edit().putString("clicks", levels[(levels.indexOf(level(ctx)) + 1) % levels.size]).apply()
        }
        fun sound(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("clickSound", false)
        fun toggleSound(ctx: Context) {
            val p = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
            p.edit().putBoolean("clickSound", !sound(ctx)).apply()
        }
    }

    fun tick() = feedback(14, 0.35f)
    fun press() = feedback(30, 0.6f)

    private fun feedback(ms: Long, volume: Float) {
        when (prefs.getString("clicks", "Strong")) {
            "Strong" -> buzz(VibrationEffect.createOneShot(ms, 255))
            "Light" -> buzz(if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                else VibrationEffect.createOneShot(8, 120))
        }
        if (prefs.getBoolean("clickSound", false)) pool.play(clickId, volume, volume, 1, 0, 1f)
    }

    private fun buzz(e: VibrationEffect) {
        try { vibrator?.takeIf { it.hasVibrator() }?.vibrate(e) } catch (_: Exception) { }
    }

    /** A 6 ms decaying tick written once as a tiny WAV file. */
    private fun clickFile(ctx: Context): File {
        val f = File(ctx.cacheDir, "click.wav")
        if (f.exists()) return f
        val rate = 44100; val n = rate * 6 / 1000
        val pcm = ShortArray(n) { i ->
            val t = i.toDouble() / rate
            (sin(2 * PI * 3200 * t) * exp(-t * 900) * 30000).toInt().toShort()
        }
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(n * 2)
        pcm.forEach { b.putShort(it) }
        FileOutputStream(f).use { it.write(b.array()) }
        return f
    }
}
