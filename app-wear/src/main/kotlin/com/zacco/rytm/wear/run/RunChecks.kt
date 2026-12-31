package com.zacco.rytm.wear.run

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Zgody potrzebne do biegu i ich polskie nazwy, żeby zegarek mógł powiedzieć, czego brakuje. */
object RunChecks {

    val heartRatePermission: String =
        if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS

    fun permissions(outdoor: Boolean): Array<String> = buildList {
        add(heartRatePermission)
        add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (outdoor) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }.toTypedArray()

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Brakujące zgody po polsku (bez dubli: dokładna i przybliżona lokalizacja to jedno). */
    fun missing(context: Context, outdoor: Boolean): List<String> =
        permissions(outdoor).filterNot { granted(context, it) }.map(::label).distinct()

    fun hasHeartRate(context: Context) = granted(context, heartRatePermission)

    private fun label(permission: String): String = when (permission) {
        heartRatePermission -> "tętno"
        Manifest.permission.ACTIVITY_RECOGNITION -> "aktywność fizyczna"
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION -> "lokalizacja"
        "android.permission.POST_NOTIFICATIONS" -> "powiadomienia"
        else -> permission.substringAfterLast('.')
    }
}
