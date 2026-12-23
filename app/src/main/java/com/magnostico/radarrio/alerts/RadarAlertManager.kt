package com.magnostico.radarrio.alerts

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Generates distinct sound tones and haptic vibration patterns matching the Arduino buzzer:
 *  - Level 1: Bus proximity (single beep every 3s)
 *  - Level 2: Bus urgent (rapid double beep every 1.2s)
 *  - Level 4: Airplane overflight sonar (melodic sonar ping every 3.5s)
 */
class RadarAlertManager(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private var toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 78)
    } catch (_: Exception) {
        null
    }

    private var lastBusBeepMs: Long = 0L
    private var lastPlaneBeepMs: Long = 0L

    fun onAlertTick(alertLevel: Int, vibrateEnabled: Boolean) {
        val now = System.currentTimeMillis()
        when (alertLevel) {
            1 -> {
                if (now - lastBusBeepMs >= 3000L) {
                    lastBusBeepMs = now
                    playTone(ToneGenerator.TONE_PROP_BEEP, 160)
                    if (vibrateEnabled) vibratePattern(longArrayOf(0, 120))
                }
            }
            2 -> {
                if (now - lastBusBeepMs >= 1300L) {
                    lastBusBeepMs = now
                    playTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                    if (vibrateEnabled) vibratePattern(longArrayOf(0, 130, 80, 150))
                }
            }
            4 -> {
                if (now - lastPlaneBeepMs >= 3500L) {
                    lastPlaneBeepMs = now
                    playTone(ToneGenerator.TONE_PROP_ACK, 200)
                    if (vibrateEnabled) vibratePattern(longArrayOf(0, 80, 110, 180))
                }
            }
            3, 5 -> {
                // Visual-only alert (muted) - optional gentle tap every 4s if vibration enabled
                if (vibrateEnabled && now - lastBusBeepMs >= 4500L) {
                    lastBusBeepMs = now
                    vibratePattern(longArrayOf(0, 60))
                }
            }
        }
    }

    private fun playTone(tone: Int, durationMs: Int) {
        try {
            toneGenerator?.startTone(tone, durationMs)
        } catch (_: Exception) {}
    }

    private fun vibratePattern(timings: LongArray) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        try {
            vib.vibrate(VibrationEffect.createWaveform(timings, -1))
        } catch (_: Exception) {}
    }

    fun onSkyAlert(silentNight: Boolean, vibrateEnabled: Boolean) {
        if (silentNight) return
        playTone(ToneGenerator.TONE_PROP_ACK, 180)
        if (vibrateEnabled) {
            vibratePattern(longArrayOf(0, 90, 90, 140))
        }
    }

    fun onDroneAlert(silent: Boolean, vibrateEnabled: Boolean) {
        if (silent) return
        playTone(ToneGenerator.TONE_PROP_BEEP2, 220)
        if (vibrateEnabled) {
            vibratePattern(longArrayOf(0, 100, 70, 100, 70, 160))
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (_: Exception) {}
        toneGenerator = null
    }
}
