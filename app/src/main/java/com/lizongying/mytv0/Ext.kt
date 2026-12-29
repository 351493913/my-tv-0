@file:Suppress("DEPRECATION")

package com.lizongying.mytv0

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast

private val Context.packageInfo: PackageInfo
    get() {
        val flag = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNING_CERTIFICATES
        }
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, flag)
        } else {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        }
    }

/**
 * Return the version code of the app which is defined in build.gradle.
 * eg:100
 */
val Context.appVersionCode: Long
    get() {
        val packageInfo = this.packageInfo
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }
    }

/**
 * Return the version name of the app which is defined in build.gradle.
 * eg:1.0.0
 */
val Context.appVersionName: String get() = packageInfo.versionName ?: ""

fun String.showToast(duration: Int = Toast.LENGTH_SHORT) {
    MyTVApplication.getInstance().toast(this, duration)
}

fun Int.getString(): String {
    return MyTVApplication.getInstance().getString(this)
}

fun Int.showToast(duration: Int = Toast.LENGTH_SHORT) {
    this.getString().showToast(duration)
}
