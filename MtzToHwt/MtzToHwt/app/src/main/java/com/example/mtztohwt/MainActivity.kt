package com.example.mtztohwt

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                MtzToHwtApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MtzToHwtApp(vm: ThemeConverterViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()

    val pickMtz = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.onMtzSelected(it) }
    }
    val pickHwt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.onHwtSelected(it) }
    }
    val saveHwt = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> uri?.let { vm.saveHwt(it) } }

    val bgArgb = IconRecolorer.parseHex(state.bgHex)
    val fgArgb = IconRecolorer.parseHex(state.fgHex)
    val canBuild = !state.isProcessing && state.hwtUri != null &&
        (state.mtzUri != null || state.scanAllApps)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MtzToHwt", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            SectionCard(title = "1. Файлы") {
                FilePicker(
                    label = "Донорская тема (.mtz), необязательно",
                    fileName = state.mtzName.ifEmpty { "Не выбрано" },
                    hasFile = state.mtzUri != null,
                    onPick = { pickMtz.launch(arrayOf("*/*")) }
                )
                if (state.mtzUri != null) {
                    TextButton(onClick = vm::onClearMtz) { Text("Убрать .mtz") }
                }
                Spacer(Modifier.height(8.dp))
                FilePicker(
                    label = "Шаблон темы (.hwt)",
                    fileName = state.hwtName.ifEmpty { "Не выбрано" },
                    hasFile = state.hwtUri != null,
                    onPick = { pickHwt.launch(arrayOf("*/*")) }
                )
            }

            SectionCard(title = "2. Цвета") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = state.bgHex,
                        onValueChange = vm::onBgHexChanged,
                        label = { Text("Фон") },
                        singleLine = true,
                        isError = bgArgb == null,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = state.fgHex,
                        onValueChange = vm::onFgHexChanged,
                        label = { Text("Символ") },
                        singleLine = true,
                        isError = fgArgb == null,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ColorSwatch(bgArgb)
                    ColorSwatch(fgArgb)
                }
            }

            SectionCard(title = "3. Настройки") {
                OutlinedTextField(
                    value = state.themeName,
                    onValueChange = vm::onThemeNameChanged,
                    label = { Text("Название итоговой темы") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Все приложения на телефоне", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Иконки тех, кого нет в .mtz и шаблоне, берутся с устройства",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = state.scanAllApps, onCheckedChange = vm::onScanAllChanged)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Интенсивность перекраски: ${(state.recolorIntensity * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = state.recolorIntensity,
                    onValueChange = vm::onIntensityChanged,
                    valueRange = 0f..1f,
                    steps = 19,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Button(
                onClick = vm::buildHwt,
                enabled = canBuild,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Собрать .hwt", fontSize = 16.sp)
            }

            if (state.isProcessing || state.statusMessage.isNotEmpty()) {
                SectionCard {
                    if (state.isProcessing) {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            state.errorMessage?.let { ErrorCard(message = it) }

            state.stats?.let { s ->
                SectionCard(title = "Статистика") {
                    StatsRow("Заменено иконками из .mtz", s.replaced)
                    StatsRow("Добавлено из .mtz", s.addedFromDonor)
                    StatsRow("Перекрашено из шаблона", s.recolored)
                    StatsRow("Взято с телефона и перекрашено", s.rendered)
                    StatsRow("Приложений на телефоне", s.installedApps)
                }
            }

            if (state.previewBitmaps.isNotEmpty()) {
                SectionCard(title = "Предпросмотр иконок") {
                    PreviewGrid(bitmaps = state.previewBitmaps)
                }
            }

            if (state.readyToSave) {
                val suggestedName = state.themeName.trim().ifEmpty { "RecoloredTheme" } + ".hwt"
                Button(
                    onClick = { saveHwt.launch(suggestedName) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary
                    )
                ) {
                    Text("Сохранить .hwt", fontSize = 16.sp)
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

// ------------------------------------------------------------------ //
//  Компоненты                                                          //
// ------------------------------------------------------------------ //

@Composable
fun SectionCard(
    title: String? = null,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun FilePicker(
    label: String,
    fileName: String,
    hasFile: Boolean,
    onPick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = onPick,
            modifier = Modifier.width(160.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(label, maxLines = 2, fontSize = 12.sp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = if (hasFile) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun ColorSwatch(argb: Int?) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(argb?.let { Color(it) } ?: Color.Gray)
    )
}

@Composable
fun StatsRow(label: String, value: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/** Сетка превью: по 5 иконок в ряд. */
@Composable
fun PreviewGrid(bitmaps: List<Bitmap>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        bitmaps.chunked(5).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                row.forEach { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
                repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
fun ErrorCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(12.dp),
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
