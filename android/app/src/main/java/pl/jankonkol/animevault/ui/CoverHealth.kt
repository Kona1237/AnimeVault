package pl.jankonkol.animevault.ui

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import coil3.disk.DiskCache
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class CoverHealth { READY, MISSING, CORRUPT, UNVERIFIED }

internal data class CoverFault(val cover: PlannedCover, val health: CoverHealth)

// Read the actual file, never Coil memory or the network. A header alone can
// survive truncation, so demand decoded pixels at thumbnail resolution.
@RequiresApi(28)
private fun decodes(file: File): Boolean = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 288).coerceAtLeast(1))
        decoder.setOnPartialImageListener { false }
    }.recycle()
    true
} catch (e: ImageDecoder.DecodeException) {
    // An I/O failure is not proof that the cached bytes need replacing.
    if (e.error == ImageDecoder.DecodeException.SOURCE_EXCEPTION) throw e
    false
}

private fun decodesLegacy(file: File): Boolean {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return false
    options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 288).coerceAtLeast(1)
    options.inJustDecodeBounds = false
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return false
    bitmap.recycle()
    return true
}

internal fun File.decodesCover() =
    if (Build.VERSION.SDK_INT >= 28) decodes(this) else decodesLegacy(this)

internal fun DiskCache.coverHealth(key: String): CoverHealth =
    if (this is TripCoverDisk) health(key) else openSnapshot(key)?.use {
        val file = it.data.toFile()
        when {
            !file.exists() -> CoverHealth.MISSING
            file.length() == 0L -> CoverHealth.CORRUPT
            file.decodesCover() -> CoverHealth.READY
            else -> CoverHealth.CORRUPT
        }
    } ?: CoverHealth.MISSING

// Unknown provenance is visible to inspection, but is not a request to
// discard a readable local image or download a new one.
internal suspend fun repairFaults(
    plan: List<PlannedCover>, healthOf: (String) -> CoverHealth,
) = coverFaults(plan, healthOf).filter { it.health != CoverHealth.UNVERIFIED }

internal suspend fun coverFaults(
    plan: List<PlannedCover>, healthOf: (String) -> CoverHealth,
): List<CoverFault> =
    plan.mapNotNull { cover ->
        currentCoroutineContext().ensureActive()
        val health = healthOf(cover.url)
        if (health == CoverHealth.READY) null else CoverFault(cover, health)
    }
