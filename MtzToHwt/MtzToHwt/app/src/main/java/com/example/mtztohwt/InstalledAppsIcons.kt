package com.example.mtztohwt

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File

/**
 * Берёт иконки приложений, установленных на телефоне, и перекрашивает их палитрой.
 * Приложения, для которых иконка уже есть в папке [outDir] (из .mtz или шаблона), пропускаются.
 */
object InstalledAppsIcons {

    data class Result(val totalApps: Int, val rendered: Int, val skipped: Int)

    /** Все приложения с иконкой на экране запуска, по одному на пакет. */
    fun launcherApps(pm: PackageManager): List<Pair<String, ResolveInfo>> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos: List<ResolveInfo> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        return infos
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it }
            .sortedBy { it.first }
    }

    fun renderMissing(
        context: Context,
        outDir: File,
        palette: IconRecolorer.Palette,
        onProgress: (done: Int, total: Int) -> Unit
    ): Result {
        val pm = context.packageManager
        val apps = launcherApps(pm)
        val existing = outDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("png", ignoreCase = true) }
            ?.map { it.nameWithoutExtension.lowercase() }
            ?.toHashSet()
            ?: hashSetOf()

        val n = IconRecolorer.targetSize
        var rendered = 0
        var skipped = 0
        apps.forEachIndexed { i, (pkg, info) ->
            if (pkg.lowercase() in existing) {
                skipped++
            } else {
                try {
                    val src = drawableToBitmap(info.loadIcon(pm), n)
                    val rec = IconRecolorer.recolorBitmap(src, palette)
                    IconRecolorer.savePng(rec, File(outDir, "$pkg.png"))
                    rec.recycle()
                    src.recycle()
                    rendered++
                } catch (e: Exception) {
                    skipped++
                }
            }
            onProgress(i + 1, apps.size)
        }
        return Result(apps.size, rendered, skipped)
    }

    private fun drawableToBitmap(d: Drawable, n: Int): Bitmap {
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, n, n)
        d.draw(c)
        return bmp
    }
}
