package com.example.mtztohwt

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Color
import java.io.File
import java.io.FileOutputStream
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Перекраска иконок. Алгоритм перенесён из IconPaletteStudio (assets/index.html), режим «Адаптивно»:
 *  - границы яркости берутся по перцентилям 5–95 % (полупрозрачные края не учитываются);
 *  - фон иконки определяется по её краям: светлый фон -> тёмные пиксели считаются символом;
 *  - яркость каждого пикселя линейно отображается между цветом фона и цветом символа;
 *  - градиенты внутри иконки выравниваются (flat), тени плитки уходят в затемнённый фон;
 *  - альфа-канал не меняется.
 */
object IconRecolorer {

    /** Размер иконок итоговой темы; выставляется по размеру шаблона. */
    @Volatile var targetSize: Int = 240

    /**
     * @param bg        цвет фона/плитки (ARGB)
     * @param fg        цвет символа (ARGB)
     * @param intensity 0..1, смешивание с исходным цветом (1 = полная перекраска)
     * @param flat      0..0.49, выравнивание градиентов (0.2 — как в IconPaletteStudio по умолчанию)
     */
    data class Palette(
        val bg: Int,
        val fg: Int,
        val intensity: Float = 1f,
        val flat: Float = 0.2f
    )

    /** Принимает "#RRGGBB" или "RRGGBB". Возвращает null, если формат неверный. */
    fun parseHex(text: String): Int? {
        val t = text.trim().removePrefix("#")
        if (!Regex("[0-9a-fA-F]{6}").matches(t)) return null
        return Color.parseColor("#$t")
    }

    fun decodeBitmap(file: File): Bitmap? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    fun readSize(file: File): Int? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        return o.outWidth.takeIf { it > 0 }
    }

    fun loadPreviewBitmap(file: File): Bitmap? = decodeBitmap(file)

    fun savePng(bmp: Bitmap, dst: File) {
        dst.parentFile?.mkdirs()
        FileOutputStream(dst).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * Масштабирует [src] до n×n. createScaledBitmap возвращает тот же объект, если размер совпадает,
     * поэтому [src] освобождается только когда создана новая копия.
     */
    fun scaleAndRelease(src: Bitmap, n: Int): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, n, n, true)
        if (scaled !== src) src.recycle()
        return scaled
    }

    /**
     * Склеивает слои background + foreground в один квадрат n×n и обрезает маской шаблона
     * (alpha маски). Результат — плоский PNG в [dst].
     */
    fun compositeLayers(bg: File, fg: File, mask: File?, dst: File) {
        val n = targetSize
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        for (f in listOf(bg, fg)) {
            val b = decodeBitmap(f) ?: continue
            val s = scaleAndRelease(b, n)
            c.drawBitmap(s, 0f, 0f, null)
            s.recycle()
        }
        if (mask != null) {
            decodeBitmap(mask)?.let { m ->
                val s = scaleAndRelease(m, n)
                val p = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
                c.drawBitmap(s, 0f, 0f, p)
                s.recycle()
            }
        }
        savePng(out, dst)
        out.recycle()
    }

    /** Заменяет все пиксели файла сплошным цветом [bgArgb], размер и альфа сохраняются. */
    fun fillSolid(src: File, dst: File, bgArgb: Int) {
        val b = decodeBitmap(src) ?: return
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val rgb = bgArgb and 0xFFFFFF
        for (i in px.indices) {
            val a = px[i] ushr 24
            px[i] = if (a == 0) 0 else (a shl 24) or rgb
        }
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        savePng(out, dst)
        out.recycle()
        b.recycle()
    }

    /**
     * Глиф (солнце, облако): все непрозрачные пиксели становятся цветом символа [fgArgb],
     * прозрачность сохраняется. Размер не меняется.
     */
    fun tintGlyph(src: File, dst: File, fgArgb: Int) {
        val b = decodeBitmap(src) ?: return
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val rgb = fgArgb and 0xFFFFFF
        for (i in px.indices) {
            val a = px[i] ushr 24
            px[i] = if (a == 0) 0 else (a shl 24) or rgb
        }
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        savePng(out, dst)
        out.recycle()
        b.recycle()
    }

    /** Копирует иконку без перекраски, приводя к [targetSize]. */
    fun resizeAndSave(src: File, dst: File) {
        val b = decodeBitmap(src) ?: return
        val s = scaleAndRelease(b, targetSize)
        savePng(s, dst)
        s.recycle()
    }

    /** Перекрашивает PNG-файл и сохраняет результат в [dst]. */
    fun recolorFile(src: File, dst: File, palette: Palette, keepSize: Boolean = false) {
        val b = decodeBitmap(src) ?: return
        val r = recolorBitmap(b, palette, keepSize)
        savePng(r, dst)
        r.recycle()
        b.recycle()
    }

    /** Перекрашивает bitmap. [input] не освобождается, владелец отвечает за него сам. */
    /**
     * Перекрашивает bitmap. [input] не освобождается, владелец отвечает за него сам.
     * [keepSize] = true сохраняет исходный размер (для фонов динамических иконок).
     */
    fun recolorBitmap(input: Bitmap, palette: Palette, keepSize: Boolean = false): Bitmap {
        val tw = if (keepSize) input.width else targetSize
        val th = if (keepSize) input.height else targetSize
        val scaled = if (input.width == tw && input.height == th) input
                     else Bitmap.createScaledBitmap(input, tw, th, true)
        val w = scaled.width
        val h = scaled.height
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled !== input) scaled.recycle()
        val out = recolorPixels(px, w, h, palette)
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    // ------------------------------------------------------------------ //
    //  Алгоритм (порт из index.html)                                       //
    // ------------------------------------------------------------------ //

    fun recolorPixels(src: IntArray, w: Int, h: Int, p: Palette): IntArray {
        val len = w * h
        val (lo, hi) = lumaBounds(src)
        val bgIsLight = detectBgIsLight(src, w, h, lo, hi)
        // Светлый фон -> тёмные пиксели это символ (fg). Иначе наоборот.
        val lut = buildLut(p.bg, p.fg, lo, hi, darkIsFg = bgIsLight, flat = p.flat)

        var solid = 0
        for (px in src) if ((px ushr 24) >= 250) solid++
        val hasTile = solid >= len * 0.4
        val shadowLimit =
            if (hasTile && bgIsLight) floor((lo + hi) / 2.0 - 0.15 * (hi - lo)).toInt() else -1
        val far = if (hasTile) farShadowMask(src, w, h, 3) else null
        val shadowRgb = Color.rgb(
            (Color.red(p.bg) * 0.3f).toInt(),
            (Color.green(p.bg) * 0.3f).toInt(),
            (Color.blue(p.bg) * 0.3f).toInt()
        )
        val t = p.intensity.coerceIn(0f, 1f)

        val out = IntArray(len)
        for (i in 0 until len) {
            val px = src[i]
            val a = px ushr 24
            if (a == 0) {
                out[i] = 0
                continue
            }
            val r = (px shr 16) and 0xff
            val g = (px shr 8) and 0xff
            val b = px and 0xff
            val l = lumaOf(px)
            val rec = if ((far != null && far[i]) || (l < shadowLimit && a < 250)) {
                shadowRgb
            } else {
                lut[l.coerceIn(0, 255)]
            }
            out[i] = (a shl 24) or blend(r, g, b, rec, t)
        }
        return out
    }

    private fun lumaOf(px: Int): Int {
        val r = (px shr 16) and 0xff
        val g = (px shr 8) and 0xff
        val b = px and 0xff
        return (77 * r + 150 * g + 29 * b) shr 8
    }

    /** Перцентили 5–95 % яркости непрозрачных пикселей. */
    private fun lumaBounds(src: IntArray): Pair<Int, Int> {
        val hist = IntArray(256)
        var total = 0
        for (px in src) {
            if ((px ushr 24) < 250) continue
            hist[lumaOf(px)]++
            total++
        }
        if (total == 0) {
            for (px in src) {
                if ((px ushr 24) < 16) continue
                hist[lumaOf(px)]++
                total++
            }
        }
        if (total == 0) return 0 to 255

        val lowTarget = max(1, floor(total * 0.05).toInt())
        val highTarget = max(lowTarget + 1, floor(total * 0.95).toInt())

        var acc = 0
        var lo = 0
        for (l in 0..255) {
            acc += hist[l]
            if (acc >= lowTarget) { lo = l; break }
        }
        acc = 0
        var hi = 255
        for (l in 0..255) {
            acc += hist[l]
            if (acc >= highTarget) { hi = l; break }
        }
        return if (hi - lo < 12) 0 to 255 else lo to hi
    }

    /** Фон иконки определяется по пикселям у её краёв. */
    private fun detectBgIsLight(src: IntArray, w: Int, h: Int, lo: Int, hi: Int): Boolean {
        val inset = max(1, Math.round(min(w, h) * 0.04f))
        var sum = 0L
        var n = 0
        for (y in 0 until h) {
            val row = y * w
            var x1 = 0
            while (x1 < w && (src[row + x1] ushr 24) < 200) x1++
            if (x1 >= w) continue
            var x2 = w - 1
            while (x2 > x1 && (src[row + x2] ushr 24) < 200) x2--
            sum += lumaOf(src[row + min(x1 + inset, x2)]) + lumaOf(src[row + max(x2 - inset, x1)])
            n += 2
        }
        for (x in 0 until w) {
            var y1 = 0
            while (y1 < h && (src[y1 * w + x] ushr 24) < 200) y1++
            if (y1 >= h) continue
            var y2 = h - 1
            while (y2 > y1 && (src[y2 * w + x] ushr 24) < 200) y2--
            sum += lumaOf(src[min(y1 + inset, y2) * w + x]) + lumaOf(src[max(y2 - inset, y1) * w + x])
            n += 2
        }
        if (n == 0) return true
        val mid = (lo + hi) / 2.0
        return sum.toDouble() / n >= mid
    }

    /** Растягивает середину шкалы: t < z -> 0, t > 1 - z -> 1. Градиенты «прилипают» к цветам. */
    private fun flatT(t: Float, z: Float): Float {
        if (z <= 0f) return t
        val zz = min(z, 0.49f)
        val u = (t - zz) / (1f - 2f * zz)
        return u.coerceIn(0f, 1f)
    }

    private fun buildLut(bg: Int, fg: Int, lo: Int, hi: Int, darkIsFg: Boolean, flat: Float): IntArray {
        val span = max(1, hi - lo).toFloat()
        return IntArray(256) { l ->
            val t = ((l - lo) / span).coerceIn(0f, 1f)
            val w = flatT(if (darkIsFg) 1f - t else t, flat)
            lerpRgb(bg, fg, w)
        }
    }

    private fun lerpRgb(c1: Int, c2: Int, w: Float): Int {
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * w + 0.5f).toInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * w + 0.5f).toInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * w + 0.5f).toInt()
        return Color.rgb(r, g, b)
    }

    /** Смешивает исходный цвет с перекрашенным: t = 1 — полностью перекрашено. Возвращает RGB без альфы. */
    private fun blend(r: Int, g: Int, b: Int, rec: Int, t: Float): Int {
        if (t >= 1f) return rec and 0xFFFFFF
        val rr = (r + ((rec shr 16 and 0xff) - r) * t + 0.5f).toInt()
        val gg = (g + ((rec shr 8 and 0xff) - g) * t + 0.5f).toInt()
        val bb = (b + ((rec and 0xff) - b) * t + 0.5f).toInt()
        return (rr shl 16) or (gg shl 8) or bb
    }

    /** Полупрозрачные пиксели дальше r px от сплошной части иконки — это тень. */
    private fun farShadowMask(src: IntArray, w: Int, h: Int, r: Int): BooleanArray {
        val n = w * h
        val solid = BooleanArray(n) { (src[it] ushr 24) >= 250 }
        val tmp = BooleanArray(n)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var v = false
                for (xx in max(0, x - r)..min(w - 1, x + r)) {
                    if (solid[row + xx]) { v = true; break }
                }
                tmp[row + x] = v
            }
        }
        val far = BooleanArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var v = false
                for (yy in max(0, y - r)..min(h - 1, y + r)) {
                    if (tmp[yy * w + x]) { v = true; break }
                }
                val al = src[y * w + x] ushr 24
                far[y * w + x] = !v && al > 0 && al < 250
            }
        }
        return far
    }
}
