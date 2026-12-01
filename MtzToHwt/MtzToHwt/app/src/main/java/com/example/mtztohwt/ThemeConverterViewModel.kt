package com.example.mtztohwt

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Всё, что нужно интерфейсу. */
data class UiState(
    val mtzUri: Uri? = null,
    val mtzName: String = "",
    val hwtUri: Uri? = null,
    val hwtName: String = "",
    val themeName: String = "",
    val bgHex: String = "#9ea7f5",
    val fgHex: String = "#ffffff",
    /** Интенсивность перекраски, 0..1. */
    val recolorIntensity: Float = 1f,
    /** Перекрасить иконки всех приложений на телефоне. */
    val scanAllApps: Boolean = true,
    val isProcessing: Boolean = false,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val stats: ConversionStats? = null,
    val previewBitmaps: List<Bitmap> = emptyList(),
    val readyToSave: Boolean = false,
    val errorMessage: String? = null
)

data class ConversionStats(
    /** Заменено иконками из .mtz. */
    val replaced: Int,
    /** Добавлено из .mtz (нет в шаблоне). */
    val addedFromDonor: Int,
    /** Перекрашено из шаблона. */
    val recolored: Int,
    /** Взято с телефона и перекрашено. */
    val rendered: Int,
    /** Всего приложений на телефоне. */
    val installedApps: Int
)

class ThemeConverterViewModel(application: Application) : AndroidViewModel(application) {

    private val archiver = ThemeArchiver(application)

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var pendingHwtFile: File? = null

    // ---------------------------------------------------------------- //
    //  Ввод пользователя                                                //
    // ---------------------------------------------------------------- //

    fun onMtzSelected(uri: Uri) {
        val name = resolveFileName(uri) ?: "donor.mtz"
        _uiState.update { it.copy(mtzUri = uri, mtzName = name, errorMessage = null, readyToSave = false, stats = null) }
    }

    fun onClearMtz() {
        _uiState.update { it.copy(mtzUri = null, mtzName = "") }
    }

    fun onHwtSelected(uri: Uri) {
        val name = resolveFileName(uri) ?: "template.hwt"
        _uiState.update { it.copy(hwtUri = uri, hwtName = name, errorMessage = null, readyToSave = false, stats = null) }
    }

    fun onThemeNameChanged(name: String) {
        _uiState.update { it.copy(themeName = name) }
    }

    fun onBgHexChanged(v: String) {
        _uiState.update { it.copy(bgHex = v) }
    }

    fun onFgHexChanged(v: String) {
        _uiState.update { it.copy(fgHex = v) }
    }

    fun onIntensityChanged(value: Float) {
        _uiState.update { it.copy(recolorIntensity = value) }
    }

    fun onScanAllChanged(on: Boolean) {
        _uiState.update { it.copy(scanAllApps = on) }
    }

    // ---------------------------------------------------------------- //
    //  Сборка                                                           //
    // ---------------------------------------------------------------- //

    fun buildHwt() {
        val s = _uiState.value
        val hwtUri = s.hwtUri ?: return setError("Выберите шаблон .hwt")
        val bg = IconRecolorer.parseHex(s.bgHex) ?: return setError("Цвет фона: нужен HEX вида #9ea7f5")
        val fg = IconRecolorer.parseHex(s.fgHex) ?: return setError("Цвет символа: нужен HEX вида #ffffff")
        if (s.mtzUri == null && !s.scanAllApps) {
            return setError("Выберите .mtz или включите перекраску всех приложений")
        }
        val name = s.themeName.trim().ifEmpty { "RecoloredTheme" }
        val palette = IconRecolorer.Palette(bg = bg, fg = fg, intensity = s.recolorIntensity)

        _uiState.update {
            it.copy(
                isProcessing = true, progress = 0f, statusMessage = "Старт…", errorMessage = null,
                readyToSave = false, stats = null, previewBitmaps = emptyList()
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                runPipeline(s.mtzUri, hwtUri, name, palette, s.scanAllApps)
            } catch (e: Exception) {
                setError("${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** Выполняется на Dispatchers.IO. StateFlow.update потокобезопасен, поэтому Main не нужен. */
    private fun runPipeline(
        mtzUri: Uri?,
        hwtUri: Uri,
        themeName: String,
        palette: IconRecolorer.Palette,
        scanAll: Boolean
    ) {
        val app = getApplication<Application>()
        val cache = app.cacheDir
        archiver.cleanUp()

        step("Распаковка шаблона…", 0.05f)
        val hwtIcons = archiver.extractTheme(hwtUri, File(cache, ThemeArchiver.DIR_HWT))

        val mtzIcons = mtzUri?.let {
            step("Распаковка .mtz…", 0.12f)
            archiver.extractTheme(it, File(cache, ThemeArchiver.DIR_MTZ))
        }

        val outIcons = File(cache, ThemeArchiver.DIR_OUT)
        val merge = archiver.buildIcons(mtzIcons, hwtIcons, outIcons, palette) { p ->
            step("Слияние и перекраска иконок шаблона…", 0.2f + 0.4f * p)
        }

        var rendered = 0
        var installed = 0
        if (scanAll) {
            val r = InstalledAppsIcons.renderMissing(app, outIcons, palette) { done, total ->
                step("Обработано $done из $total приложений", 0.6f + 0.3f * done / total.coerceAtLeast(1))
            }
            rendered = r.rendered
            installed = r.totalApps
        }

        step("Упаковка иконок (STORED)…", 0.92f)
        val iconsZip = File(cache, "icons_packed.zip")
        archiver.packIconsStored(outIcons, iconsZip)

        step("Сборка итогового .hwt…", 0.95f)
        val previews: List<Bitmap> = outIcons.listFiles()
            ?.filter { it.isFile && it.extension.equals("png", true) && !archiver.isSpecial(it.name) }
            ?.shuffled()
            ?.take(9)
            ?.mapNotNull { IconRecolorer.loadPreviewBitmap(it) }
            ?: emptyList()

        val tempHwt = File(cache, "$themeName.hwt")
        assembleHwtToFile(app, hwtUri, iconsZip, themeName, tempHwt)
        pendingHwtFile = tempHwt

        _uiState.update {
            it.copy(
                isProcessing = false,
                progress = 1f,
                statusMessage = "Готово!",
                stats = ConversionStats(
                    replaced = merge.replaced,
                    addedFromDonor = merge.added,
                    recolored = merge.recolored,
                    rendered = rendered,
                    installedApps = installed
                ),
                previewBitmaps = previews,
                readyToSave = true,
                errorMessage = null
            )
        }
    }

    // ---------------------------------------------------------------- //
    //  Сохранение                                                       //
    // ---------------------------------------------------------------- //

    fun saveHwt(outputUri: Uri) {
        val src = pendingHwtFile ?: run { setError("Нет готового файла для сохранения"); return }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                getApplication<Application>().contentResolver.openOutputStream(outputUri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
                pendingHwtFile = null
                src.delete()
                archiver.cleanUp()
                _uiState.update { it.copy(statusMessage = "Файл сохранён!") }
            } catch (e: Exception) {
                setError("Ошибка сохранения: ${e.message}")
            }
        }
    }

    // ---------------------------------------------------------------- //
    //  Помощники                                                        //
    // ---------------------------------------------------------------- //

    private fun step(msg: String, p: Float) {
        _uiState.update { it.copy(statusMessage = msg, progress = p.coerceIn(0f, 1f)) }
    }

    private fun setError(msg: String) {
        _uiState.update { it.copy(errorMessage = msg, isProcessing = false) }
    }

    private fun resolveFileName(uri: Uri): String? {
        val app = getApplication<Application>()
        val cursor = app.contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
        )
        return cursor?.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    override fun onCleared() {
        super.onCleared()
        archiver.cleanUp()
        _uiState.value.previewBitmaps.forEach { it.recycle() }
    }
}

/**
 * Собирает .hwt: копирует записи шаблона, заменяет `icons` на STORED-архив
 * и правит `<title>` в description.xml.
 */
private fun assembleHwtToFile(
    app: Application,
    originalHwtUri: Uri,
    iconsZip: File,
    newTitle: String,
    dest: File
) {
    val iconsBytes = iconsZip.readBytes()
    val escaped = newTitle.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    dest.outputStream().use { fos ->
        ZipOutputStream(fos).use { zos ->
            app.contentResolver.openInputStream(originalHwtUri)?.use { input ->
                ZipInputStream(input.buffered()).use { zis ->
                    var entry: ZipEntry? = zis.nextEntry
                    while (entry != null) {
                        when (entry.name) {
                            ThemeArchiver.ICONS_ENTRY -> {
                                val crc = CRC32().apply { update(iconsBytes) }
                                val ne = ZipEntry(ThemeArchiver.ICONS_ENTRY).apply {
                                    method = ZipEntry.STORED
                                    size = iconsBytes.size.toLong()
                                    compressedSize = iconsBytes.size.toLong()
                                    this.crc = crc.value
                                }
                                zos.putNextEntry(ne)
                                zos.write(iconsBytes)
                                zos.closeEntry()
                            }
                            ThemeArchiver.DESC_ENTRY -> {
                                var xml = zis.readBytes().toString(Charsets.UTF_8)
                                xml = Regex("<title>[^<]*</title>").replaceFirst(
                                    xml, Regex.escapeReplacement("<title>$escaped</title>")
                                )
                                zos.putNextEntry(ZipEntry(ThemeArchiver.DESC_ENTRY))
                                zos.write(xml.toByteArray(Charsets.UTF_8))
                                zos.closeEntry()
                            }
                            else -> {
                                zos.putNextEntry(ZipEntry(entry.name))
                                zis.copyTo(zos)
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
