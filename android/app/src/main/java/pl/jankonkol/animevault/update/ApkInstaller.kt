package pl.jankonkol.animevault.update

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

internal enum class InstallResult { PROMPT_OPENED, PERMISSION_REQUIRED }

internal fun requestApkInstallPermission(context: Context): Boolean {
    if (context.packageManager.canRequestPackageInstalls()) return true
    val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(settings)
    return false
}

internal fun validateApkIdentity(context: Context, file: File, artifact: UpdateManifest.Apk) {
    val manager = context.packageManager
    @Suppress("DEPRECATION")
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }
    val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)?.toApkIdentity()
    val installed = manager.getPackageInfo(context.packageName, flags).toApkIdentity()
    requireMatchingApk(artifact, installed, archive)
}

internal data class ApkIdentity(
    val packageName: String,
    val buildNumber: Long,
    val version: String?,
    val signers: Set<String>,
)

@Suppress("DEPRECATION")
private fun PackageInfo.toApkIdentity(): ApkIdentity {
    val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    return ApkIdentity(
        packageName,
        if (modern) longVersionCode else versionCode.toLong(),
        versionName,
        (if (modern) signingInfo?.apkContentsSigners else signatures).orEmpty().map { it.toCharsString() }.toSet(),
    )
}

internal fun requireMatchingApk(artifact: UpdateManifest.Apk, installed: ApkIdentity, archive: ApkIdentity?) {
    if (archive == null || archive.packageName != installed.packageName || archive.packageName != artifact.packageName ||
        archive.buildNumber != artifact.buildNumber || archive.buildNumber <= installed.buildNumber ||
        archive.version != artifact.version || archive.signers.isEmpty() || archive.signers != installed.signers
    ) throw Ed25519UpdateVerifier.Rejected(Ed25519UpdateVerifier.Reason.APK)
}

internal fun launchApkInstaller(context: Context, apk: HomeWifiUpdateClient.VerifiedApk): InstallResult {
    if (!requestApkInstallPermission(context)) return InstallResult.PERMISSION_REQUIRED
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk.file)
    val install = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("APK", uri) }
    val flags = PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY
    val component = context.packageManager.queryIntentActivities(install, flags)
        .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        .distinct().singleOrNull() ?: throw ActivityNotFoundException("No unique system APK installer")
    context.startActivity(install.setComponent(component))
    return InstallResult.PROMPT_OPENED
}
