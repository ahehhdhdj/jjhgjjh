package com.example.mtztohwt

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Handles all ZIP / file-system operations for the .mtz → .hwt pipeline:
 *
 *  1. Unpack .mtz and .hwt archives (and their nested `icons` sub-archives)
 *     into the app's cacheDir.
 *  2. Merge icon sets (replace matches, add extras, recolour the rest).
 *  3. Re-pack the updated icons folder as a STORED (uncompressed) ZIP —
 *     this is required by EMUI / MagicOS theme manager.
 *  4. Assemble the final .hwt archive and write it to a SAF Uri.
 */
class ThemeArchiver(private val context: Context) {

    companion object {
        /** Sub-directory names inside cacheDir used as working areas. */
        const val DIR_MTZ = "mtz_work"
        const val DIR_HWT = "hwt_work"
        const val DIR_OUT = "out_work"

        /** Name of the nested icons archive / directory inside both theme types. */
        const val ICONS_ENTRY = "icons"

        /** Name of the theme metadata file. */
        const val DESC_ENTRY = "description.xml"

        /** Buffer size for stream copies. */
        private const val BUF = 65_536
    }

    // ------------------------------------------------------------------ //
    //  Extraction                                                          //
    // ------------------------------------------------------------------ //

    /**
     * Unpacks the archive at [uri] into [workDir] (created fresh each call).
     * If a top-level entry named `icons` is itself a ZIP, it is unpacked
     * into [workDir]/icons/.
     * Returns the directory that contains the flat PNG icon files.
     */
    fun extractTheme(uri: Uri, workDir: File): File {
        workDir.deleteRecursively()
        workDir.mkdirs()

        context.contentResolver.openInputStream(uri)?.use { input ->
            unzip(input, workDir)
        }

        // The `icons` entry may be a file (nested ZIP) or already a directory.
        val iconsEntry = File(workDir, ICONS_ENTRY)
        return if (iconsEntry.isFile) {
            // It's a nested ZIP – unpack into icons/
            val iconsDir = File(workDir, "icons_unpacked")
            iconsDir.mkdirs()
            FileInputStream(iconsEntry).use { fis ->
                unzip(fis, iconsDir)
            }
            iconsEntry.delete()
            iconsDir
        } else if (iconsEntry.isDirectory) {
            iconsEntry
        } else {
            // Some .mtz themes put icons directly under res/drawable-xxhdpi/
            val res = File(workDir, "res/drawable-xxhdpi")
            if (res.isDirectory) res else workDir
        }
    }

    /**
     * Unpacks every entry of the ZIP stream [src] into [destDir].
     * Handles path traversal safely.
     */
    private fun unzip(src: InputStream, destDir: File) {
        ZipInputStream(BufferedInputStream(src)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                // Guard against path traversal attacks.
                val outFile = File(destDir, name).canonicalFile
                if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) {
                    entry = zis.nextEntry
                    continue
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        zis.copyTo(fos, BUF)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    // ------------------------------------------------------------------ //
    //  Icon merging                                                        //
    // ------------------------------------------------------------------ //

    /**
     * Data class returned after merging icon sets.
     *
     * @param replaced   Count of hwt icons replaced by an mtz icon with the same package name.
     * @param added      Count of mtz icons added to hwt (no prior entry in hwt).
     * @param recolored  Count of hwt icons recoloured to match the mtz palette.
     * @param previewFiles Up to 5 output PNG files suitable for UI preview.
     */
    data class MergeResult(
        val replaced: Int,
        val added: Int,
        val recolored: Int,
        val previewFiles: List<File>
    )

    /** Файлы в icons, которые не являются иконками приложений (маски, рамки и т.п.). */
    private val SPECIAL_PREFIXES = listOf("background", "icon_", "portal_ring", "ic_onekey")

    fun isSpecial(name: String) = SPECIAL_PREFIXES.any { name.startsWith(it) }

    /** Алиасы системных пакетов Honor/Huawei/AOSP: все используют один донорский значок. */
    private val ALIASES: Map<String, List<String>> = mapOf(
        "com.android.settings" to listOf("com.hihonor.settings", "com.huawei.settings"),
        "com.android.contacts" to listOf("com.hihonor.contacts", "com.huawei.contacts",
            "com.android.contacts.activities.dialtactsactivity"),
        "com.android.deskclock" to listOf("com.hihonor.deskclock", "com.huawei.deskclock"),
        "com.android.mms" to listOf("com.hihonor.mms", "com.huawei.mms"),
        "com.android.soundrecorder" to listOf("com.hihonor.soundrecorder", "com.huawei.soundrecorder"),
        "com.hihonor.camera" to listOf("com.huawei.camera", "com.android.camera"),
        "com.hihonor.notepad" to listOf("com.huawei.notepad", "com.android.notepad",
            "com.example.android.notepad"),
        "com.hihonor.photos" to listOf("com.huawei.photos", "com.android.photos",
            "com.android.gallery3d"),
        "com.google.android.calendar" to listOf("com.android.calendar"),
        "com.android.thememanager" to listOf("com.android.android.thememanager",
            "com.hihonor.android.thememanager", "com.huawei.android.thememanager")
    )

    /**
     * Собирает папку иконок итоговой темы:
     *  1. копирует всё из шаблона (маски, динамические иконки, папки остаются как есть);
     *  2. иконки, для которых есть файл в .mtz, заменяет на донорские (приоритет donor > шаблон);
     *  3. остальные иконки шаблона перекрашивает палитрой;
     *  4. добавляет иконки из .mtz, которых нет в шаблоне.
     *
     * [mtzIconDir] может быть null, если донорская тема не выбрана.
     */
    fun buildIcons(
        mtzIconDir: File?,
        hwtIconDir: File,
        outputIconDir: File,
        palette: IconRecolorer.Palette,
        onProgress: (Float) -> Unit
    ): MergeResult {
        outputIconDir.deleteRecursively()
        hwtIconDir.copyRecursively(outputIconDir, overwrite = true)

        // Календарь: динамический фон с датой рисует лаунчер, и цвет текста в теме не задаётся.
        // Убираем его, чтобы лаунчер взял статичную иконку из .mtz (пиктограмма в цветах палитры).
        File(outputIconDir, "dynamic_icons/com.android.calendar").deleteRecursively()

        val donor: Map<String, File> = mtzIconDir?.let { buildIconMap(it) } ?: emptyMap()
        val aliasToDonor = HashMap<String, String>()
        for ((d, aliases) in ALIASES) {
            if (d in donor) aliases.forEach { aliasToDonor[it] = d }
        }

        val sample = outputIconDir.listFiles()
            ?.firstOrNull { it.isFile && it.extension.equals("png", true) && !isSpecial(it.name) }
        IconRecolorer.targetSize = sample?.let { IconRecolorer.readSize(it) } ?: 240

        val mask = File(outputIconDir, "icon_mask.png").takeIf { it.isFile }
        val tmpDir = File(outputIconDir.parentFile, "layer_tmp").apply { deleteRecursively(); mkdirs() }

        class Item(val key: String, val src: File, val folder: File?)
        val items = ArrayList<Item>()
        outputIconDir.listFiles()?.forEach { f ->
            if (f.isFile && f.extension.equals("png", true) && !isSpecial(f.name)) {
                items += Item(f.nameWithoutExtension.lowercase(), f, null)
            } else if (f.isDirectory && File(f, "foreground.png").isFile && File(f, "background.png").isFile) {
                val flat = File(tmpDir, f.name + ".png")
                IconRecolorer.compositeLayers(File(f, "background.png"), File(f, "foreground.png"), mask, flat)
                items += Item(f.name.lowercase(), flat, f)
            }
        }

        var replaced = 0
        var recolored = 0
        val handled = HashSet<String>()
        val total = (items.size + donor.size).toFloat().coerceAtLeast(1f)
        var processed = 0

        for (item in items) {
            handled += item.key
            val outFile = File(outputIconDir, (item.folder?.name ?: item.src.nameWithoutExtension) + ".png")
            val donorFile = donor[item.key] ?: aliasToDonor[item.key]?.let { donor[it] }
            item.folder?.deleteRecursively()

            if (donorFile != null) {
                IconRecolorer.resizeAndSave(donorFile, outFile)
                replaced++
            } else {
                IconRecolorer.recolorFile(item.src, outFile, palette)
                recolored++
            }
            processed++
            onProgress(processed / total)
        }
        tmpDir.deleteRecursively()

        // Фоны динамических иконок (погода, часы, календарь) лежат отдельными PNG в dynamic_icons/
        // и выводятся лаунчером напрямую. Перекрашиваем только фоны, глифы оставляем как есть.
        outputIconDir.resolve("dynamic_icons").walkTopDown()
            .filter { it.isFile && it.extension.equals("png", true) && it.name.contains("background", true) }
            .forEach { f ->
                // Фон погоды делаем сплошным (без градиента), остальные фоны — перекраской с сохранением светотени.
                if (f.parentFile?.name?.contains("totemweather", ignoreCase = true) == true) {
                    IconRecolorer.fillSolid(f, f, palette.bg)
                } else {
                    IconRecolorer.recolorFile(f, f, palette, keepSize = true)
                }
            }

        // Глифы погоды (солнце, облака) — отдельные PNG в папках *totemweather*: красим в цвет символа.
        outputIconDir.resolve("dynamic_icons").listFiles()
            ?.filter { it.isDirectory && it.name.contains("totemweather", ignoreCase = true) }
            ?.forEach { dir ->
                dir.listFiles()
                    ?.filter { it.isFile && it.extension.equals("png", true) && !it.name.contains("background", true) }
                    ?.forEach { IconRecolorer.tintGlyph(it, it, palette.fg) }
            }

        var added = 0
        for ((key, f) in donor) {
            if (key !in handled && !key.contains(' ')) {
                IconRecolorer.resizeAndSave(f, File(outputIconDir, f.name))
                added++
            }
        }
        onProgress(1f)

        return MergeResult(replaced, added, recolored, emptyList())
    }

    // ------------------------------------------------------------------ //
    //  Packing                                                             //
    // ------------------------------------------------------------------ //

    /**
     * Packs all files in [iconDir] into a STORED (no-compression) ZIP at
     * [destZip].  EMUI / MagicOS requires the nested `icons` archive to use
     * STORED entries with explicit CRC32 and size; otherwise the theme loader
     * rejects the archive.
     */
    fun packIconsStored(iconDir: File, destZip: File) {
        destZip.parentFile?.mkdirs()
        FileOutputStream(destZip).use { fos ->
            ZipOutputStream(fos).use { zos ->
                val buf = ByteArray(BUF)
                iconDir.walkTopDown()
                    .filter { it.isFile }
                    .sorted()
                    .forEach { file ->
                        val relativePath = file.relativeTo(iconDir).path.replace('\\', '/')
                        val bytes = file.readBytes()

                        val crc = CRC32()
                        crc.update(bytes)

                        val entry = ZipEntry(relativePath).apply {
                            method = ZipEntry.STORED
                            size = bytes.size.toLong()
                            compressedSize = bytes.size.toLong()
                            this.crc = crc.value
                        }
                        zos.putNextEntry(entry)
                        zos.write(bytes)
                        zos.closeEntry()
                    }
            }
        }
    }

    /**
     * Assembles the final .hwt archive from [hwtWorkDir] by:
     *  1. Replacing the `icons` entry with the new packed [iconsZip].
     *  2. Updating `<title>` in `description.xml` to [newTitle].
     *  3. Writing all other entries from the original hwt verbatim.
     *
     * The result is written to [outputUri] via the SAF content resolver.
     */
    fun assembleHwt(
        originalHwtUri: Uri,
        hwtWorkDir: File,
        iconsZip: File,
        newTitle: String,
        outputUri: Uri
    ) {
        val iconsBytes = iconsZip.readBytes()

        context.contentResolver.openOutputStream(outputUri)?.use { outStream ->
            ZipOutputStream(outStream).use { zos ->

                // Re-open the original hwt to copy non-icons entries.
                context.contentResolver.openInputStream(originalHwtUri)?.use { input ->
                    ZipInputStream(BufferedInputStream(input)).use { zis ->
                        var entry: ZipEntry? = zis.nextEntry
                        while (entry != null) {
                            when {
                                // Replace `icons` with our freshly packed zip.
                                entry.name == ICONS_ENTRY -> {
                                    val newEntry = ZipEntry(ICONS_ENTRY).apply {
                                        method = ZipEntry.STORED
                                        size = iconsBytes.size.toLong()
                                        compressedSize = iconsBytes.size.toLong()
                                        val crc = CRC32()
                                        crc.update(iconsBytes)
                                        this.crc = crc.value
                                    }
                                    zos.putNextEntry(newEntry)
                                    zos.write(iconsBytes)
                                    zos.closeEntry()
                                }

                                // Patch title in description.xml.
                                entry.name == DESC_ENTRY -> {
                                    var xml = zis.readBytes().toString(Charsets.UTF_8)
                                    xml = patchTitle(xml, newTitle)
                                    val xmlBytes = xml.toByteArray(Charsets.UTF_8)
                                    val newEntry = ZipEntry(DESC_ENTRY).apply {
                                        method = ZipEntry.DEFLATED
                                    }
                                    zos.putNextEntry(newEntry)
                                    zos.write(xmlBytes)
                                    zos.closeEntry()
                                }

                                // Copy everything else verbatim (wallpaper, preview, etc.)
                                else -> {
                                    val newEntry = ZipEntry(entry.name).apply {
                                        method = ZipEntry.DEFLATED
                                    }
                                    zos.putNextEntry(newEntry)
                                    zis.copyTo(zos, BUF)
                                    zos.closeEntry()
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ //
    //  Cleanup                                                             //
    // ------------------------------------------------------------------ //

    /** Deletes all temporary working directories from cacheDir. */
    fun cleanUp() {
        for (name in listOf(DIR_MTZ, DIR_HWT, DIR_OUT, "icons_packed.zip")) {
            File(context.cacheDir, name).deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ //
    //  Utilities                                                           //
    // ------------------------------------------------------------------ //

    /**
     * Builds a map of `iconKey → File` for all PNG files under [dir],
     * searching recursively.
     */
    private fun buildIconMap(dir: File): Map<String, File> {
        val map = mutableMapOf<String, File>()
        dir.walkTopDown()
            .filter { it.isFile && it.extension.equals("png", ignoreCase = true) }
            .forEach { file ->
                map[iconKey(file)] = file
            }
        return map
    }

    /**
     * Returns the canonical key for an icon file: the filename without
     * extension and without path, lowercased.
     *
     * Example: `res/drawable-xxhdpi/com.android.settings.png` → `com.android.settings`
     */
    private fun iconKey(file: File): String =
        file.nameWithoutExtension.lowercase()

    /**
     * Replaces the content of the first `<title>` element in [xml] with
     * [newTitle].  Falls back to prepending a title element if none exists.
     */
    private fun patchTitle(xml: String, newTitle: String): String {
        val escaped = newTitle
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

        // Replace existing <title>…</title> (first occurrence only).
        val patched = Regex("<title>[^<]*</title>").replaceFirst(
            xml, "<title>$escaped</title>"
        )
        // If no <title> was found, insert one after the root tag opening.
        return if (patched == xml) {
            xml.replaceFirst(Regex("<HwTheme[^>]*>"), "$0\n    <title>$escaped</title>")
        } else {
            patched
        }
    }
}
