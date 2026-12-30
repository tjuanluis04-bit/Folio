@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.folio.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
private fun <T> Choice(label: String, options: List<Pair<String, T>>, selected: T, onPick: (T) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (name, v) -> FilterChip(selected == v, { onPick(v) }, { Text(name) }) }
    }
}

@Composable
fun SettingsDialog(s: Style, onChange: (Style) -> Unit, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("Listo") } },
        title = { Text("Formato") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choice("Página (PDF)", listOf("A4" to 0, "A5" to 1, "Carta" to 2), s.page) { onChange(s.copy(page = it)) }
                Choice("Orientación (PDF)", listOf("Vertical" to false, "Horizontal" to true), s.landscape) { onChange(s.copy(landscape = it)) }
                Choice("Márgenes (PDF)", listOf("Estrechos" to 36f, "Normales" to 56f, "Amplios" to 80f), s.margin) { onChange(s.copy(margin = it)) }
                Choice("Fuente", listOf("Serif" to 0, "Sans" to 1, "Mono" to 2), s.font) { onChange(s.copy(font = it)) }
                Choice("Tamaño de letra (PDF)", listOf("10" to 10f, "12" to 12f, "14" to 14f, "16" to 16f), s.size) { onChange(s.copy(size = it)) }
                Choice("Interlineado", listOf("1.15" to 1.15f, "1.3" to 1.3f, "1.6" to 1.6f), s.spacing) { onChange(s.copy(spacing = it)) }
                Choice("Texto", listOf("A la izquierda" to false, "Justificado" to true), s.justify) { onChange(s.copy(justify = it)) }
                Choice("Calidad de imagen", listOf("Baja" to 0, "Media" to 1, "Alta" to 2), s.quality) { onChange(s.copy(quality = it)) }
                Choice("Álbum: fotos por página (PDF)", listOf("No" to 0, "1" to 1, "2" to 2, "4" to 4, "6" to 6), s.grid) { onChange(s.copy(grid = it)) }
            }
        })
}

@Composable
fun ImageOptions(b: Block, onChange: (Block) -> Unit) {
    Choice("Tamaño", listOf("Pequeña" to 0.33f, "Mediana" to 0.66f, "Completa" to 1f), b.width) { onChange(b.copy(width = it)) }
    Choice("Alineación", listOf("Izquierda" to 0, "Centro" to 1, "Derecha" to 2), b.align) { onChange(b.copy(align = it)) }
}

@Composable
fun Menu(items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier, anchor: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        anchor { open = true }
        DropdownMenu(open, { open = false }) {
            items.forEach { (label, action) -> DropdownMenuItem({ Text(label) }, { open = false; action() }) }
        }
    }
}

// Renders the real PDF, so the preview matches the export
private fun render(c: Context, d: Doc): List<ImageBitmap> {
    val f = File(c.cacheDir, "preview.pdf")
    f.outputStream().use { writePdf(c, d, it) }
    return PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
        List(minOf(r.pageCount, 15)) { i ->
            r.openPage(i).use { p ->
                val bmp = Bitmap.createBitmap(p.width * 3 / 2, p.height * 3 / 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp.asImageBitmap()
            }
        }
    }
}

@Composable
fun Preview(d: Doc, onClose: () -> Unit) {
    val c = LocalContext.current
    val result by produceState<Result<List<ImageBitmap>>?>(null, d) {
        value = withContext(Dispatchers.IO) { runCatching { render(c, d) } }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(12.dp)) {
                TextButton(onClose) { Text("Cerrar") }
                val r = result
                if (r == null) CircularProgressIndicator()
                else r.fold({ pages ->
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(pages) { Image(it, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
                    }
                }, { Text("No se pudo generar: ${it.message}") })
            }
        }
    }
}

typealias Marker = (open: String, close: String, atLineStart: Boolean) -> Unit

@Composable
fun RichField(text: String, label: String, onFocus: (Marker?) -> Unit, onChange: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(text)) }
    var focused by remember { mutableStateOf(false) }
    val mark: Marker = { open, close, atLineStart ->
        val t = value.text
        val sel = value.selection
        val a = if (atLineStart) t.lastIndexOf('\n', sel.min - 1) + 1 else sel.min
        val b = if (atLineStart) a else sel.max
        val new = t.substring(0, a) + open + t.substring(a, b) + close + t.substring(b)
        value = TextFieldValue(new, if (atLineStart) TextRange(sel.max + open.length) else TextRange(a + open.length, b + open.length))
        onChange(new)
    }
    DisposableEffect(Unit) { onDispose { if (focused) onFocus(null) } }
    OutlinedTextField(value, { value = it; onChange(it.text) }, Modifier.fillMaxWidth().onFocusChanged {
        if (it.isFocused) onFocus(mark) else if (focused) onFocus(null)
        focused = it.isFocused
    }, label = { Text(label) }, minLines = 4)
}

// Sits in the bottom bar, right above the keyboard
@Composable
fun FormatBar(mark: Marker) {
    val focus = LocalFocusManager.current
    Row(Modifier.navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(4.dp)) {
        TextButton({ mark("**", "**", false) }) { Text("N", fontWeight = FontWeight.Bold) }
        TextButton({ mark("*", "*", false) }) { Text("K", fontStyle = FontStyle.Italic) }
        TextButton({ mark("~~", "~~", false) }) { Text("S", textDecoration = TextDecoration.LineThrough) }
        TextButton({ mark("==", "==", false) }) { Text("Resaltar") }
        listOf("rojo" to 0xFFC62828, "azul" to 0xFF1565C0, "verde" to 0xFF2E7D32).forEach { (name, hex) ->
            TextButton({ mark("{$name:", "}", false) }) {
                Text("A", color = androidx.compose.ui.graphics.Color(hex), fontWeight = FontWeight.Bold)
            }
        }
        TextButton({ mark("- ", "", true) }) { Text("Lista") }
        TextButton({ mark("[", "](https://)", false) }) { Text("Enlace") }
        TextButton({ focus.clearFocus() }) { Text("Listo") }
    }
}

@Composable
fun PhotoViewer(name: String, onClose: () -> Unit) {
    val c = LocalContext.current
    val bmp = remember(name) { BitmapFactory.decodeFile(File(c.filesDir, name).path)?.asImageBitmap() }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).clickable(onClick = onClose)) {
            bmp?.let { Image(it, "Foto", Modifier.fillMaxSize()) }
        }
    }
}
