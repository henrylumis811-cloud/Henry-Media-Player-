package com.henrylumis.mediaprayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.audiofx.Visualizer
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * RVH Music visual engine.
 *
 * The renderer deliberately does not own playback timing. It consumes the
 * Android audio session only for visualization and remains best-effort: any
 * capture failure falls back to a quiet ambient motion instead of touching
 * the playback engine.
 *
 * Signal pipeline:
 *   FFT -> logarithmic perceptual bands -> attack/release smoothing ->
 *   bass/energy/onset envelope -> Aura renderer.
 *
 * Aura is the single permanent RVH visual language. The analysis pipeline is
 * retained underneath it so its response stays musical and smooth.
 */
class VisualizerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var visualizer: Visualizer? = null
    private var fftBytes: ByteArray? = null
    private var fallbackMode = false
    private var fallbackPhase = 0f

    private var tempoBpm = 120f
    private var tempoConfidence = 0f
    private var lastEnergy = 0f
    private var lastPeakAtMs = 0L
    private val beatIntervalsMs = ArrayDeque<Long>()
    private var adaptiveFluxMean = 0.035f
    private var adaptiveFluxDeviation = 0.02f
    private var beatPulse = 0f
    private var beatPhase = 0f
    private var previousSpectrum = FloatArray(0)
    private var motionPhase = 0f
    private var lastFrameAtMs = 0L

    // Aura is decorative; rendering at the display refresh rate wastes CPU on
    // budget devices without improving the FFT-driven response (captured far
    // less frequently). A 30 fps ceiling keeps motion smooth while reducing
    // repeated shader/particle drawing work.
    private companion object { const val FRAME_INTERVAL_MS = 33L }

    private fun invalidateAura() {
        if (renderingEnabled) postInvalidateDelayed(FRAME_INTERVAL_MS)
    }

    private var attachedPlayer: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private var isPlaying = true
    private var renderingEnabled = false
    private var levelScale = 1f
    private var lowEnergy = 0f
    private var highEnergy = 0f

    private val bandCount = 64
    private val bands = FloatArray(bandCount)
    private val peakBands = FloatArray(bandCount)
    private val targetBands = FloatArray(bandCount)
    private var bass = 0f
    private var mids = 0f
    private var treble = 0f
    private var rms = 0f
    private var onset = 0f
    private var previousBass = 0f
    private var lastOnsetAtMs = 0L

    /** Optional external amplitude listener (0f..1f), used by the shader background. */
    var onAmplitude: ((Float) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun attachTo(player: ExoPlayer) {
        renderingEnabled = true
        if (attachedPlayer === player) {
            setPlaying(player.isPlaying)
            return
        }
        detachPlayerListener()
        attachedPlayer = player
        resetSignalState()

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && visualizer == null && !fallbackMode) {
                    trySetupVisualizer(player.audioSessionId)
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                resetSignalState()
            }
        }
        playerListener = listener
        player.addListener(listener)

        if (player.audioSessionId != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) {
            trySetupVisualizer(player.audioSessionId)
        }
        setPlaying(player.isPlaying)
        invalidateAura()
    }

    fun setPlaying(playing: Boolean) {
        val wasPlaying = isPlaying
        isPlaying = playing
        if (playing && !wasPlaying) {
            levelScale = 1f
            invalidateAura()
        } else if (!playing && wasPlaying) {
            invalidateAura()
        }
    }

    private fun trySetupVisualizer(sessionId: Int) {
        if (sessionId == 0 || sessionId == androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) return
        try {
            releaseVisualizerOnly()
            val v = Visualizer(sessionId)
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                }
                override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    fftBytes = fft
                    if (renderingEnabled) {
                        if (isPlaying) updateSignalModel(fft)
                        invalidateAura()
                    }
                }
            }, Visualizer.getMaxCaptureRate() / 2, true, true)
            v.enabled = true
            visualizer = v
            fallbackMode = false
        } catch (e: Exception) {
            Log.w("VisualizerView", "Real audio capture unavailable; using ambient fallback", e)
            releaseVisualizerOnly()
            fallbackMode = true
        }
    }

    private fun releaseVisualizerOnly() {
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (_: Exception) {
        } finally {
            visualizer = null
        }
    }

    private fun detachPlayerListener() {
        val player = attachedPlayer
        val listener = playerListener
        if (player != null && listener != null) {
            try { player.removeListener(listener) } catch (_: Exception) { }
        }
        attachedPlayer = null
        playerListener = null
    }

    private fun resetSignalState() {
        tempoBpm = 120f
        tempoConfidence = 0f
        lastEnergy = 0f
        lastPeakAtMs = 0L
        beatIntervalsMs.clear()
        motionPhase = 0f
        lastFrameAtMs = SystemClock.elapsedRealtime()
        fallbackPhase = 0f
        bass = 0f
        mids = 0f
        treble = 0f
        rms = 0f
        onset = 0f
        previousBass = 0f
        lastOnsetAtMs = 0L
        adaptiveFluxMean = 0.035f
        adaptiveFluxDeviation = 0.02f
        beatPulse = 0f
        beatPhase = 0f
        previousSpectrum = FloatArray(0)
        lowEnergy = 0f
        highEnergy = 0f
        bands.fill(0f)
        peakBands.fill(0f)
        targetBands.fill(0f)
        invalidateAura()
    }

    fun release() {
        renderingEnabled = false
        detachPlayerListener()
        releaseVisualizerOnly()
    }

    /** Builds perceptual bands plus an onset signal from positive spectral flux. */
    private fun updateSignalModel(bytes: ByteArray?) {
        if (bytes == null || bytes.size < 16) return
        try {
            val binCount = bytes.size / 2
            val maxBin = (binCount - 1).coerceAtLeast(2)
            val spectrum = FloatArray(binCount)
            var totalEnergy = 0f
            var flux = 0f
            var bassEnergy = 0f
            var midEnergy = 0f
            var trebleEnergy = 0f

            for (bin in 1..maxBin) {
                val idx = bin * 2
                val re = bytes[idx].toInt()
                val im = bytes[idx + 1].toInt()
                val magnitude = (hypot(re.toDouble(), im.toDouble()).toFloat() / 128f).coerceIn(0f, 1f)
                spectrum[bin] = magnitude
                val previous = if (bin < previousSpectrum.size) previousSpectrum[bin] else 0f
                flux += max(0f, magnitude - previous)
            }

            for (i in 0 until bandCount) {
                val lo = max(1, expBin(i.toFloat() / bandCount, maxBin))
                val hi = max(lo + 1, expBin((i + 1f) / bandCount, maxBin))
                var sum = 0f
                var count = 0
                for (bin in lo..min(hi, maxBin)) {
                    sum += spectrum[bin]
                    count++
                }
                val value = (sum / count.coerceAtLeast(1)).coerceIn(0f, 1f)
                targetBands[i] = sqrt(value)
                totalEnergy += value
                val normalized = (i + 0.5f) / bandCount
                when {
                    normalized < 0.20f -> bassEnergy += value
                    normalized < 0.65f -> midEnergy += value
                    else -> trebleEnergy += value
                }
            }

            for (i in 0 until bandCount) {
                val target = targetBands[i]
                val current = bands[i]
                val coefficient = if (target > current) 0.42f else 0.105f
                bands[i] = current + (target - current) * coefficient
                peakBands[i] = max(bands[i], peakBands[i] - 0.015f)
            }

            val rawBass = (bassEnergy / 13f).coerceIn(0f, 1f)
            val rawMid = (midEnergy / 29f).coerceIn(0f, 1f)
            val rawTreble = (trebleEnergy / 23f).coerceIn(0f, 1f)
            val rawRms = (totalEnergy / bandCount).coerceIn(0f, 1f)
            bass = bass * 0.72f + rawBass * 0.28f
            mids = mids * 0.76f + rawMid * 0.24f
            treble = treble * 0.79f + rawTreble * 0.21f
            rms = rms * 0.80f + rawRms * 0.20f
            lowEnergy = lowEnergy * 0.84f + rawBass * 0.16f
            highEnergy = highEnergy * 0.88f + rawTreble * 0.12f

            // Adaptive spectral-flux threshold: a loud sustained section does not
            // continually trigger Aura, while genuine new transients still punch through.
            val normalizedFlux = (flux / max(1f, maxBin * 0.22f)).coerceIn(0f, 1f)
            adaptiveFluxMean = adaptiveFluxMean * 0.96f + normalizedFlux * 0.04f
            val deviation = abs(normalizedFlux - adaptiveFluxMean)
            adaptiveFluxDeviation = adaptiveFluxDeviation * 0.96f + deviation * 0.04f
            val threshold = adaptiveFluxMean + max(0.012f, adaptiveFluxDeviation * 2.0f)
            val now = SystemClock.elapsedRealtime()
            if (normalizedFlux > threshold && normalizedFlux > 0.018f && now - lastOnsetAtMs > 105L) {
                onset = (normalizedFlux - threshold).coerceAtLeast(0f) * 8f
                onset = onset.coerceIn(0f, 1f)
                beatPulse = max(beatPulse, onset)
                lastOnsetAtMs = now
                updateTempoFromEnergy(normalizedFlux, now)
                beatPhase = 0f
            }
            onset *= 0.84f
            beatPulse *= 0.88f
            previousSpectrum = spectrum
            previousBass = bass
            lastEnergy = lastEnergy * 0.84f + rawRms * 0.16f
        } catch (_: Exception) {
            // Visualization must never affect playback.
        }
    }

    private fun expBin(normalized: Float, maxBin: Int): Int {
        // 30 Hz .. Nyquist-ish visual range, compressed into available FFT bins.
        val minBin = 1f
        val max = maxBin.toFloat().coerceAtLeast(2f)
        return (minBin * (max / minBin).let { ratio -> kotlin.math.exp(ln(ratio) * normalized) })
            .toInt().coerceIn(1, maxBin)
    }

    private fun updateTempoFromEnergy(energy: Float, now: Long) {
        val threshold = (lastEnergy * 1.18f + 0.035f).coerceAtLeast(0.10f)
        val isPeak = energy > threshold && energy > lastEnergy + 0.018f
        if (isPeak && lastPeakAtMs > 0L) {
            val interval = now - lastPeakAtMs
            if (interval in 300L..1000L) {
                beatIntervalsMs.addLast(interval)
                while (beatIntervalsMs.size > 8) beatIntervalsMs.removeFirst()
                val sorted = beatIntervalsMs.toList().sorted()
                val median = sorted[sorted.size / 2].toFloat()
                val detected = (60_000f / median).coerceIn(60f, 180f)
                val weight = if (tempoConfidence < 0.5f) 0.30f else 0.12f
                tempoBpm += (detected - tempoBpm) * weight
                tempoConfidence = (tempoConfidence + 0.10f).coerceAtMost(1f)
            }
        }
        if (isPeak) lastPeakAtMs = now
        lastEnergy = lastEnergy * 0.84f + energy * 0.16f
    }

    private fun advanceMotionClock() {
        val now = SystemClock.elapsedRealtime()
        if (lastFrameAtMs == 0L) lastFrameAtMs = now
        val dt = ((now - lastFrameAtMs).coerceIn(0L, 50L)) / 1000f
        lastFrameAtMs = now
        if (isPlaying) {
            val beatsPerSecond = tempoBpm / 60f
            motionPhase = (motionPhase + dt * beatsPerSecond * (2f * PI.toFloat())) % (2f * PI.toFloat())
            beatPhase = (beatPhase + dt * beatsPerSecond).let { it - kotlin.math.floor(it) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!renderingEnabled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (!isPlaying) {
            levelScale *= 0.88f
            if (levelScale < 0.01f) levelScale = 0f
        }
        advanceMotionClock()

        if (fallbackMode || fftBytes == null) {
            fallbackPhase = motionPhase
            val ambient = (0.10f + 0.08f * (0.5f + 0.5f * sin(fallbackPhase))).coerceIn(0f, 1f)
            bass = bass * 0.92f + ambient * 0.08f
            rms = rms * 0.92f + ambient * 0.08f
        }

        onAmplitude?.invoke(rms.coerceIn(0f, 1f))

        drawAura(canvas, w, h)

        onset *= if (isPlaying) 0.91f else 0.82f
        if (isPlaying || levelScale > 0f) invalidateAura()
    }

    /**
     * Refined RVH radial spectrum.
     *
     * The artwork remains the centrepiece. A quiet circular rail anchors the
     * spectrum, individual bars have clean spacing and rounded ends, and short
     * peak markers add definition without turning the ring into a noisy equalizer.
     * Rendering stays allocation-light: no per-frame shaders, paths or arrays.
     */
    private fun drawAura(canvas: Canvas, w: Float, h: Float) {
        val size = min(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = size * 0.385f
        val barCount = 72
        val step = (2f * PI.toFloat()) / barCount
        val detail = (mids * 0.52f + treble * 0.48f).coerceIn(0f, 1f)
        val energy = if (isPlaying) 1f else levelScale.coerceIn(0f, 1f)
        val fallback = if (fallbackMode || fftBytes == null) {
            (0.08f + 0.10f * (0.5f + 0.5f * sin(motionPhase))).coerceIn(0f, 0.22f)
        } else 0f
        val density = resources.displayMetrics.density

        // Fine circular rail and a softer outer guide give the bars a deliberate
        // mechanical frame while preserving the original ring artwork beneath.
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.shader = null
        strokePaint.color = 0x5538DDF2
        strokePaint.strokeWidth = max(1f, density * 0.8f)
        canvas.drawCircle(cx, cy, baseRadius - size * 0.008f, strokePaint)
        strokePaint.color = 0x2227C7E4
        strokePaint.strokeWidth = max(1f, density * 1.1f)
        canvas.drawCircle(cx, cy, baseRadius + size * 0.078f, strokePaint)

        for (i in 0 until barCount) {
            val angle = i * step - (PI.toFloat() / 2f)
            val bandIndex = (i * bandCount / barCount).coerceIn(0, bandCount - 1)
            val live = max(bands[bandIndex], fallback * (0.38f + 0.62f * abs(sin(i * 0.71f + motionPhase))))
            val level = (0.07f + live * 0.93f + bass * 0.055f + beatPulse * 0.035f)
                .coerceIn(0.055f, 1.12f) * energy
            val inner = baseRadius + size * 0.009f
            val length = size * (0.010f + level * (0.052f + detail * 0.010f))
            val outer = inner + length
            val x1 = cx + cos(angle) * inner
            val y1 = cy + sin(angle) * inner
            val x2 = cx + cos(angle) * outer
            val y2 = cy + sin(angle) * outer

            // Cyan -> turquoise -> restrained violet, matching RVH's established
            // palette without the harsh rainbow effect of generic visualizers.
            val t = i.toFloat() / (barCount - 1)
            val r: Int
            val g: Int
            val bl: Int
            if (t < 0.68f) {
                val q = t / 0.68f
                r = (18f + 0f * q).toInt()
                g = (190f + 58f * q).toInt().coerceIn(0, 255)
                bl = (242f - 18f * q).toInt().coerceIn(0, 255)
            } else {
                val q = (t - 0.68f) / 0.32f
                r = (18f + 92f * q).toInt().coerceIn(0, 255)
                g = (248f - 82f * q).toInt().coerceIn(0, 255)
                bl = (224f + 20f * q).toInt().coerceIn(0, 255)
            }
            val color = android.graphics.Color.rgb(r, g, bl)

            // Low-intensity underglow, then a crisp core stroke.
            strokePaint.color = color
            strokePaint.alpha = (52f * energy).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = density * 5.2f
            canvas.drawLine(x1, y1, x2, y2, strokePaint)

            strokePaint.alpha = (220f * energy).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = density * (1.7f + level * 0.85f)
            canvas.drawLine(x1, y1, x2, y2, strokePaint)

            // Peak-hold cap: short and subtle, so transients are readable but
            // the circular silhouette stays clean.
            val peak = max(0f, peakBands[bandIndex] - bands[bandIndex] * 0.72f)
            if (peak > 0.035f && energy > 0.02f) {
                val capRadius = outer + size * (0.006f + peak * 0.018f)
                val capInner = capRadius - size * 0.008f
                strokePaint.color = if (t > 0.68f) 0xFFD8B6FF.toInt() else 0xFFB8F8FF.toInt()
                strokePaint.alpha = (150f * energy).toInt().coerceIn(0, 255)
                strokePaint.strokeWidth = density * 1.35f
                canvas.drawLine(
                    cx + cos(angle) * capInner,
                    cy + sin(angle) * capInner,
                    cx + cos(angle) * capRadius,
                    cy + sin(angle) * capRadius,
                    strokePaint
                )
            }
        }
        strokePaint.alpha = 255
        strokePaint.shader = null
    }

}
