package com.voico.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Process-lifetime singleton that owns the Shizuku UserService binding.
 *
 * Holding the [ServiceConnection] + [Shizuku.UserServiceArgs] here (instead of
 * in MainActivity) prevents the classic leak where an Activity recreation
 * forgets its args and every re-bind spawns another `keyservice` process.
 * A `binding` guard also stops concurrent bind requests from racing.
 */
object KeyListenerController {

    private const val TAG = "VoicoListener"

    private var appContext: Context? = null
    private var service: IUserKeyService? = null
    private var args: Shizuku.UserServiceArgs? = null
    private var binding = false

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    fun isRunning(): Boolean = service != null

    /** App-process side of the AIDL callback (invoked from the shell process). */
    private val callback = object : IKeyEventCallback.Stub() {
        override fun onQuickClick() {
            Log.i(TAG, "quick click received via AIDL callback")
            val ctx = appContext ?: return
            // Best-effort: on Android 10+ a background startActivity() is often
            // blocked; the UserService also runs `am start` as shell, which is
            // the reliable path over the lock screen. The overlay is
            // singleTop and de-dupes launches <1.5s apart, so both firing is OK.
            try {
                val intent = Intent(ctx, AssistantOverlayActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                ctx.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "callback startActivity failed (shell am-start fallback covers this)", e)
            }
        }

        override fun onError(message: String?) {
            Log.w(TAG, "key listener error: $message")
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            val svc = IUserKeyService.Stub.asInterface(binder)
            service = svc
            pushSettings(svc)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            service = null
        }
    }

    private fun overlayComponent(): String {
        val ctx = appContext ?: return ""
        return "${ctx.packageName}/${AssistantOverlayActivity::class.java.name}"
    }

    private fun pushSettings(svc: IUserKeyService?) {
        val ctx = appContext ?: return
        val memory = ContactMemory(ctx)
        try {
            svc?.start(
                memory.devicePath,
                memory.keyCode,
                memory.triggerMode,
                memory.longPressMs,
                memory.maxDurationMs,
                overlayComponent(),
                callback
            )
        } catch (e: Exception) {
            Log.w(TAG, "UserService.start failed", e)
        }
    }

    fun start() {
        val ctx = appContext ?: return
        if (!isShizukuGranted()) {
            Log.w(TAG, "cannot start listener: Shizuku permission not granted")
            return
        }
        val running = service
        if (running != null) {
            // Already bound (this is also how changed settings are applied).
            pushSettings(running)
            return
        }
        if (binding) return
        val newArgs = Shizuku.UserServiceArgs(
            ComponentName(ctx, UserKeyService::class.java)
        )
            .processNameSuffix("keyservice")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
        args = newArgs
        binding = true
        try {
            Shizuku.bindUserService(newArgs, connection)
        } catch (e: Exception) {
            binding = false
            Log.w(TAG, "bindUserService failed", e)
        }
    }

    fun stop() {
        try {
            service?.stop()
        } catch (_: Exception) {
        }
        args?.let { a ->
            try {
                Shizuku.unbindUserService(a, connection, true)
            } catch (_: Exception) {
            }
        }
        service = null
        args = null
        binding = false
    }

    private fun isShizukuGranted(): Boolean = try {
        !Shizuku.isPreV11() && Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }
}
