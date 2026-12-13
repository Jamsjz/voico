package com.voico.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Routes call audio to the loudspeaker (or back to the earpiece) for calls
 * Voico places.
 *
 * There is no API to say "start this ACTION_CALL on speaker", so we set the
 * communication device right after dialling — retrying a few times (many
 * dialers only accept routing while connecting/connected) and, when
 * READ_PHONE_STATE is granted, once more exactly on OFFHOOK (call answered).
 */
object SpeakerRouter {

    private const val TAG = "VoicoSpeaker"
    private val handler = Handler(Looper.getMainLooper())

    /** Bumped per call so stale retries from a previous call stop applying. */
    @Volatile private var generation = 0

    // TelephonyCallback instance (API 31+), kept as Any to avoid class-loading
    // the API-31 type on older devices. Null when not registered.
    @Volatile private var phoneCallback: Any? = null
    @Volatile private var callbackManager: TelephonyManager? = null

    fun schedule(context: Context, onSpeaker: Boolean) {
        val ctx = context.applicationContext
        val audioManager = ctx.getSystemService(AudioManager::class.java) ?: return
        val gen = ++generation
        unregisterPhoneCallback()

        // Timed attempts: covers ringing/connecting on dialers that ignore
        // routing changes made too early or too late.
        for (delayMs in longArrayOf(400, 1200, 2500, 4000)) {
            handler.postDelayed({
                if (gen == generation && !isCallIdle(ctx)) apply(audioManager, onSpeaker)
            }, delayMs)
        }

        // Precise hook: apply again the moment the call is answered.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val tm = ctx.getSystemService(TelephonyManager::class.java) ?: return
                val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        when (state) {
                            TelephonyManager.CALL_STATE_OFFHOOK -> {
                                if (gen == generation) apply(audioManager, onSpeaker)
                                handler.postDelayed({ unregisterPhoneCallback() }, 1_000)
                            }
                            TelephonyManager.CALL_STATE_IDLE -> unregisterPhoneCallback()
                        }
                    }
                }
                phoneCallback = callback
                callbackManager = tm
                tm.registerTelephonyCallback(
                    ctx.mainExecutor,
                    callback as TelephonyCallback
                )
            } catch (e: Exception) {
                Log.w(TAG, "phone-state callback registration failed", e)
                phoneCallback = null
                callbackManager = null
            }
        }
    }

    private fun unregisterPhoneCallback() {
        val callback = phoneCallback ?: return
        try {
            @Suppress("UNCHECKED_CAST")
            (callbackManager as? TelephonyManager)?.unregisterTelephonyCallback(
                callback as TelephonyCallback
            )
        } catch (_: Exception) {
        }
        phoneCallback = null
        callbackManager = null
    }

    /** True when no call is active; used to stop pointless retries after hangup. */
    private fun isCallIdle(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return try {
                val tm = context.getSystemService(TelephonyManager::class.java)
                tm?.callState == TelephonyManager.CALL_STATE_IDLE
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    private fun apply(audioManager: AudioManager, onSpeaker: Boolean) {
        try {
            if (audioManager.mode != AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val wanted = if (onSpeaker) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == wanted }
                val ok = device != null && audioManager.setCommunicationDevice(device)
                Log.i(TAG, "setCommunicationDevice(speaker=$onSpeaker) -> $ok device=$device")
                if (!ok) applyLegacy(audioManager, onSpeaker)
            } else {
                applyLegacy(audioManager, onSpeaker)
            }
        } catch (e: Exception) {
            Log.w(TAG, "applying speaker route failed", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacy(audioManager: AudioManager, onSpeaker: Boolean) {
        audioManager.isSpeakerphoneOn = onSpeaker
        Log.i(TAG, "legacy isSpeakerphoneOn=$onSpeaker")
    }
}
