package com.android.quickstep

import android.app.AppOpsManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.IDeviceIdleController
import android.os.PowerManager
import android.os.RemoteException
import android.os.ServiceManager
import android.os.UserHandle
import android.provider.Settings
import android.util.Log

/** Manages package-level Recents task locks and their battery-unrestricted state. */
class LockedTaskManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val contentResolver = appContext.contentResolver
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val appOpsManager = appContext.getSystemService(AppOpsManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val packageManager = appContext.packageManager

    fun getLockedPackages(): Set<String> {
        val locked = Settings.System.getStringForUser(
            contentResolver,
            Settings.System.RECENTS_LOCKED_TASKS,
            UserHandle.USER_CURRENT
        ) ?: return emptySet()
        return locked.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun isPackageLocked(packageName: String): Boolean = packageName in getLockedPackages()

    fun setPackageLocked(packageName: String, locked: Boolean) {
        val tasks = getLockedPackages().toMutableSet()
        if (locked) {
            if (tasks.add(packageName)) {
                snapshotBatteryState(packageName)
            }
            applyBatteryUnrestricted(packageName)
        } else {
            if (tasks.remove(packageName)) {
                restoreBatteryState(packageName)
            }
        }
        Settings.System.putStringForUser(
            contentResolver,
            Settings.System.RECENTS_LOCKED_TASKS,
            tasks.joinToString(","),
            UserHandle.USER_CURRENT
        )
    }

    private fun packageUid(packageName: String): Int {
        return try {
            packageManager.getApplicationInfo(packageName, 0).uid
        } catch (e: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Package not found: $packageName", e)
            -1
        }
    }

    private fun snapshotBatteryState(packageName: String) {
        if (prefs.contains(packageName)) return
        val uid = packageUid(packageName)
        if (uid < 0) return
        val whitelisted = try {
            powerManager.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query battery whitelist state for $packageName", e)
            false
        }
        val opMode = try {
            appOpsManager.checkOpNoThrow(
                AppOpsManager.OP_RUN_ANY_IN_BACKGROUND, uid, packageName
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query battery AppOps state for $packageName", e)
            AppOpsManager.MODE_ALLOWED
        }
        prefs.edit().putString(packageName, "$whitelisted,$opMode").apply()
    }

    private fun applyBatteryUnrestricted(packageName: String) {
        setBatteryState(packageName, true, AppOpsManager.MODE_ALLOWED)
    }

    private fun restoreBatteryState(packageName: String) {
        val saved = prefs.getString(packageName, null)
        if (saved == null) {
            setBatteryState(packageName, false, AppOpsManager.MODE_ALLOWED)
            return
        }
        val parts = saved.split(',')
        val whitelisted = parts.getOrNull(0)?.toBoolean() ?: false
        val opMode = parts.getOrNull(1)?.toIntOrNull() ?: AppOpsManager.MODE_ALLOWED
        setBatteryState(packageName, whitelisted, opMode)
        prefs.edit().remove(packageName).apply()
    }

    private fun setBatteryState(packageName: String, whitelisted: Boolean, opMode: Int) {
        val uid = packageUid(packageName)
        if (uid < 0) return
        try {
            appOpsManager.setMode(
                AppOpsManager.OP_RUN_ANY_IN_BACKGROUND, uid, packageName, opMode
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set battery AppOps mode for $packageName", e)
        }
        try {
            val idle = IDeviceIdleController.Stub.asInterface(
                ServiceManager.getService("deviceidle")
            )
            if (idle != null) {
                if (whitelisted) {
                    idle.addPowerSaveWhitelistApp(packageName)
                } else {
                    idle.removePowerSaveWhitelistApp(packageName)
                }
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed to update battery whitelist for $packageName", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission to update battery whitelist for $packageName", e)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update battery whitelist for $packageName", e)
        }
    }

    companion object {
        private const val TAG = "LockedTaskManager"
        private const val PREFS_NAME = "recents_locked_battery_state"

        @JvmStatic
        private var sInstance: LockedTaskManager? = null

        @JvmStatic
        @Synchronized
        fun getInstance(context: Context): LockedTaskManager {
            val current = sInstance
            if (current != null) return current
            return LockedTaskManager(context.applicationContext).also { sInstance = it }
        }
    }
}