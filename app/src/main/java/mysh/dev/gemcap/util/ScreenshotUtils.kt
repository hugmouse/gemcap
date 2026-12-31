package mysh.dev.gemcap.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.View
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import androidx.core.view.drawToBitmap
import java.io.File
import java.io.FileOutputStream

private const val TAG = "ScreenshotUtils"
private const val BOOKMARK_PREVIEWS_DIR = "bookmark_previews"

object ScreenshotUtils {

    private const val DEFAULT_TOP_CROP_DP = 110

    /**
     * Captures a screenshot of the given view, crops the top UI area, and scales it down
     *
     * @param view The view to capture
     * @param density The density to use for dp to px conversion
     * @param topCropDp The height in dp to crop from the top (status bar + control bar)
     * @return The processed ImageBitmap, or null if capture fails
     */
    fun captureAndCropScreenshot(
        view: View,
        density: Density,
        topCropDp: Int = DEFAULT_TOP_CROP_DP
    ): ImageBitmap? {
        return try {
            val scaledBitmap = captureAndCrop(view, density, topCropDp)
            val result = scaledBitmap.asImageBitmap()
            // Don't recycle — asImageBitmap() wraps the bitmap
            result
        } catch (e: Exception) {
            Log.e(TAG, "Failed to capture screenshot", e)
            null
        }
    }

    /**
     * Saves a bookmark preview screenshot to internal storage
     * @return the file path if successful, null otherwise
     */
    fun saveBookmarkPreview(
        context: Context,
        view: View,
        density: Density,
        bookmarkId: String
    ): String? {
        return try {
            val scaledBitmap = captureAndCrop(view, density, DEFAULT_TOP_CROP_DP)

            val dir = File(context.filesDir, BOOKMARK_PREVIEWS_DIR)
            if (!dir.exists()) dir.mkdirs()

            val file = File(dir, "$bookmarkId.jpg")
            FileOutputStream(file).use { out ->
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            scaledBitmap.recycle()

            // Store a portable relative path; load/delete resolve it
            // against filesDir (see resolvePreviewFile).
            "$BOOKMARK_PREVIEWS_DIR/${file.name}"
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save bookmark preview", e)
            null
        }
    }

    /**
     * Captures a view, crops the top area, and scales down by 4x.
     * Caller manages the returned bitmap's lifecycle.
     */
    private fun captureAndCrop(view: View, density: Density, topCropDp: Int): Bitmap {
        val bitmap = view.drawToBitmap()
        val topCropHeight = with(density) { topCropDp.dp.toPx() }.toInt()

        val croppedBitmap = if (bitmap.height > topCropHeight) {
            Bitmap.createBitmap(
                bitmap,
                0,
                topCropHeight,
                bitmap.width,
                bitmap.height - topCropHeight
            )
        } else {
            bitmap
        }

        val scaledBitmap = croppedBitmap.scale(
            croppedBitmap.width / 4,
            croppedBitmap.height / 4
        )

        if (bitmap != croppedBitmap) bitmap.recycle()
        if (croppedBitmap != scaledBitmap) croppedBitmap.recycle()

        return scaledBitmap
    }

    /**
     * Resolves a stored preview path against [filesDir]. Relative values
     * (the current format, "bookmark_previews/<file>") resolve directly.
     * Legacy absolute values resolve to the same-named file under
     * [filesDir] when that exists on this device (portable across
     * reinstalls/restores where the old absolute prefix is stale);
     * otherwise the stored absolute path is used as-is.
     */
    private fun resolvePreviewFile(filesDir: File, storedPath: String): File {
        val stored = File(storedPath)
        if (!stored.isAbsolute) return File(filesDir, storedPath)
        val portable = File(filesDir, "$BOOKMARK_PREVIEWS_DIR/${stored.name}")
        return if (portable.exists()) portable else stored
    }

    /**
     * Loads a bookmark preview from storage, resolving relative stored
     * paths against this context's filesDir.
     */
    fun loadBookmarkPreview(context: Context, path: String?): ImageBitmap? {
        if (path == null) return null
        return try {
            val file = resolvePreviewFile(context.filesDir, path)
            if (!file.exists()) return null
            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bookmark preview", e)
            null
        }
    }

    /**
     * Loads a bookmark preview from a stored path as-is. Kept for callers
     * without a Context: legacy absolute paths still work, but relative
     * paths resolve against the process working directory rather than
     * filesDir — prefer the Context overload for those.
     */
    fun loadBookmarkPreview(path: String?): ImageBitmap? {
        if (path == null) return null
        return try {
            val file = File(path)
            if (!file.exists()) return null
            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bookmark preview", e)
            null
        }
    }

    /**
     * Deletes a bookmark preview file, resolving relative stored paths
     * against this context's filesDir.
     */
    fun deleteBookmarkPreview(context: Context, path: String?) {
        if (path == null) return
        try {
            resolvePreviewFile(context.filesDir, path).delete()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete bookmark preview", e)
        }
    }

    /**
     * Deletes a bookmark preview file from a stored path as-is. Kept for
     * callers without a Context; see [loadBookmarkPreview] for the
     * relative-path caveat.
     */
    fun deleteBookmarkPreview(path: String?) {
        if (path == null) return
        try {
            File(path).delete()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete bookmark preview", e)
        }
    }
}
