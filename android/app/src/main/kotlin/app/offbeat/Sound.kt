package app.offbeat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Sleep sounds, made on the phone as they play. No files, no loops to notice. */
enum class Sound(val id: String) {
    BROWN("brown"), PINK("pink"), RAIN("rain");

    fun source(rate: Int, seed: Long = System.nanoTime()): () -> Float = when (this) {
        BROWN -> brown(Rng(seed))
        PINK -> pink(Rng(seed))
        RAIN -> rain(rate, Rng(seed))
    }

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** Small and fast, good enough for noise. */
private class Rng(seed: Long) {
    private var x = seed or 1
    fun next(): Float { // -1..1
        x = x xor (x shl 13); x = x xor (x ushr 7); x = x xor (x shl 17)
        return (x shr 40).toFloat() / (1 shl 23)
    }
    fun unit() = (next() + 1) / 2
}

/** White noise summed with a slow leak, so it falls 6 dB per octave without wandering off. */
private fun brown(r: Rng): () -> Float {
    var y = 0f
    return { y = y * 0.997f + r.next() * 0.03f; y * 0.8f }
}

/** Paul Kellet's filter for noise that falls 3 dB per octave. */
private fun pink(r: Rng): () -> Float {
    var a = 0f; var b = 0f; var c = 0f; var d = 0f; var e = 0f; var f = 0f; var g = 0f
    return {
        val w = r.next()
        a = 0.99886f * a + w * 0.0555179f
        b = 0.99332f * b + w * 0.0750759f
        c = 0.96900f * c + w * 0.1538520f
        d = 0.86650f * d + w * 0.3104856f
        e = 0.55000f * e + w * 0.5329522f
        f = -0.7616f * f - w * 0.0168980f
        val out = a + b + c + d + e + f + g + w * 0.5362f
        g = w * 0.115926f
        out * 0.09f
    }
}

/** A soft wash that swells slowly, with drops of different sizes landing in it. */
private fun rain(rate: Int, r: Rng): () -> Float {
    class Drop(var amp: Float = 0f, var decay: Float = 0f, var phase: Double = 0.0, var step: Double = 0.0)

    val wash = pink(r)
    val drops = Array(12) { Drop() }
    var low = 0f; var high = 0f; var swell = 0.0; var turn = 0
    return {
        val w = wash()
        low += (w - low) * 0.02f // takes the rumble out
        high += ((w - low) - high) * 0.45f // and the hiss
        swell += 2 * PI / (rate * 11.0)
        var out = high * (1.6f + 0.25f * sin(swell).toFloat())
        if (r.unit() < 38f / rate) drops[turn++ % drops.size].apply {
            val size = r.unit()
            amp = 0.015f + 0.06f * size * size * size
            decay = exp(-1f / (rate * (0.004f + 0.012f * size)))
            phase = 0.0
            step = 2 * PI * (2600 - 1700 * size + 500 * r.next()) / rate
        }
        for (d in drops) if (d.amp > 1e-4f) {
            out += d.amp * (1 - cos(d.phase.coerceAtMost(PI)).toFloat()) / 2 * sin(d.phase).toFloat()
            d.phase += d.step
            d.amp *= d.decay
        }
        out
    }
}

class SoundPlayer(val kind: Sound) {
    /** 0 to 100. Squared, because hearing is not linear, and capped so the top is still gentle. */
    @Volatile var volume = 20
    @Volatile private var on = true

    fun gain(v: Int = volume) = (v.coerceIn(0, 100) / 100f).let { it * it }

    fun start() = Thread(::run, "sleep-sound").apply { isDaemon = true; start() }.let { }
    fun stop() { on = false }

    private fun run() {
        val rate = 44100
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, rate * 4 / 2)).build()
        } catch (e: RuntimeException) {
            android.util.Log.w(TAG, "sound: ${e.message}")
            return
        }
        try {
            track.play()
            // Left and right are separate sources, which sounds wide instead of inside the head.
            val left = kind.source(rate, 1 + System.nanoTime())
            val right = kind.source(rate, 7 + System.nanoTime() * 31)
            val buf = ShortArray(4096)
            var g = 0f
            while (on || g > 0.0005f) {
                val to = if (on) gain() else 0f
                for (i in buf.indices step 2) {
                    g += (to - g) * 0.00005f // glides over half a second, no clicks
                    buf[i] = pcm(left() * g)
                    buf[i + 1] = pcm(right() * g)
                }
                if (track.write(buf, 0, buf.size) < 0) break
            }
        } catch (e: IllegalStateException) {
            android.util.Log.w(TAG, "sound: ${e.message}")
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private fun pcm(v: Float) = (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
}
