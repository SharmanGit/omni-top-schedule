package ru.topacademy.omni.domain.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import ru.topacademy.omni.BuildConfig
import java.security.MessageDigest

object AppIntegrityChecker {

    private const val EXPECTED_RELEASE_SHA256 =
        "FB0927E605897E07511899DDE0D370447A508AC619E02E6924D0BA22F3903D0A"
    private const val EXPECTED_PACKAGE_NAME = "ru.topacademy.omni"

    fun isValidSignature(context: Context): Boolean {
        if (BuildConfig.DEBUG) return true
        if (context.packageName != EXPECTED_PACKAGE_NAME) return false

        return try {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo ?: return false
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES
                )
                @Suppress("DEPRECATION")
                info.signatures
            } ?: return false

            val digest = MessageDigest.getInstance("SHA-256")
            signatures.any { sig ->
                val hash = digest.digest(sig.toByteArray())
                    .joinToString("") { "%02X".format(it) }
                hash == EXPECTED_RELEASE_SHA256
            }
        } catch (_: Exception) {
            false
        }
    }
}
