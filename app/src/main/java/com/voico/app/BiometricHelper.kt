package com.voico.app

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.os.Build

/**
 * Fingerprint availability for the call-authentication gate.
 * The gate only applies on phones with an enrolled fingerprint/biometric
 * (e.g. the side power-button sensor); elsewhere it is skipped entirely.
 */
object BiometricHelper {

    fun isAvailable(context: Context): Boolean = statusCode(context) == STATUS_SUCCESS

    /** BiometricManager-style result code, or [STATUS_NO_SENSOR] pre-API 29. */
    fun statusCode(context: Context): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return -1
            bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val bm = context.getSystemService(BiometricManager::class.java) ?: return -1
            @Suppress("DEPRECATION")
            bm.canAuthenticate()
        } else {
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) {
                STATUS_SUCCESS
            } else {
                STATUS_NO_SENSOR
            }
        }
    }

    fun statusText(context: Context): String = when (statusCode(context)) {
        STATUS_SUCCESS -> "Fingerprint available"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
        STATUS_NO_SENSOR -> "No fingerprint sensor on this phone"
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Fingerprint sensor unavailable right now"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "No fingerprint enrolled — add one in system Settings"
        BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "Biometric update required by the system"
        else -> "Fingerprint not available"
    }

    private const val STATUS_SUCCESS = 0 // BiometricManager.BIOMETRIC_SUCCESS
    private const val STATUS_NO_SENSOR = -2
}
