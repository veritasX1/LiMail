package io.github.veritasx1.limail

import android.app.Activity
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.view.HapticFeedbackConstants

/**
 * „E-Mail gesendet“ (card 59d926f2): a short soft whoosh (shared/klang/gesendet.py, made by us, free) and a light tap,
 * like Apple Mail's sent sound. Quiet when the phone is on silent or vibrate or in Nicht stören – then only the tap
 * (not in Nicht stören either). Sonification stream: it follows the system's touch sounds volume, never the music.
 */
object SentSound {
    private var pool: SoundPool? = null
    private var sound = 0
    private var ready = false

    fun prepare(activity: Activity) {
        if (pool != null) return
        pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build().also { p ->
            p.setOnLoadCompleteListener { _, _, status -> ready = status == 0 }
            sound = p.load(activity.applicationContext, R.raw.gesendet, 1)
        }
    }

    fun play(activity: Activity) {
        val audio = activity.getSystemService(AudioManager::class.java)
        val notifications = activity.getSystemService(NotificationManager::class.java)
        val allowed = notifications?.currentInterruptionFilter.let { it == null || it <= NotificationManager.INTERRUPTION_FILTER_ALL }
        if (!allowed) return   // Nicht stören: nothing at all
        activity.window?.decorView?.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        if (audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        prepare(activity)
        if (ready) pool?.play(sound, 1f, 1f, 1, 0, 1f)
    }
}
