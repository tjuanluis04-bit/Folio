package dev.folio.app

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File

private fun icon(d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    .build()

private object Ico {
    val chapter = icon("M6 3h12v18l-6-4-6 4z")
    val text = icon("M4 6h16M4 12h16M4 18h10")
    val image = icon("M3 5h18v14H3zM3 17l5-5 4 4 3-3 6 6M15 9h.01")
    val up = icon("M6 14l6-6 6 6")
    val down = icon("M6 10l6 6 6-6")
    val trash = icon("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13")
    val pdf = icon("M6 3h8l4 4v14H6zM14 3v4h4M9 13h6M9 17h6")
    val epub = icon("M12 6C9 4 6 4 3 5v14c3-1 6-1 9 1 3-2 6-2 9-1V5c-3-1-6-1-9 1zM12 6v14")
}

private val light = lightColorScheme(
    primary = Color(0xFF23408E), secondaryContainer = Color(0xFFDCE3F7),
    background = Color(0xFFF3F5FA), surface = Color(0xFFF3F5FA),
    surfaceContainerHighest = Color.White, surfaceContainer = Color.White)
private val dark = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF0B2470), secondaryContainer = Color(0xFF2B3A66),
    background = Color(0xFF10131C), surface = Color(0xFF10131C),
    surfaceContainerHighest = Color(0xFF1C2130), surfaceContainer = Color(0xFF1C2130))

class MainActivity : ComponentActivity() {
    private val vm: Vm by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(if (isSystemInDarkTheme()) dark else light) { Editor(vm) } }
    }
    override fun onStop() {
        vm.flush()
        super.onStop()
    }
}

@Composable
private fun Editor(vm: Vm) {
    val d = vm.doc
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val pickImage = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let { u -> vm.addImage(u, false) } }
    val pickCover = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let { u -> vm.addImage(u, true) } }
    val pdf = rememberLauncherForActivityResult(CreateDocument("application/pdf")) { it?.let { u -> vm.export(u, ::writePdf) } }
    val epub = rememberLauncherForActivityResult(CreateDocument("application/epub+zip")) { it?.let { u -> vm.export(u, ::writeEpub) } }
    val onlyImages = PickVisualMediaRequest(PickVisualMedia.ImageOnly)
    val file = d.title.ifBlank { "libro" }.replace(Regex("""[\\/:*?"<>|]"""), "_")

    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    var count by remember { mutableIntStateOf(d.blocks.size) }
    LaunchedEffect(d.blocks.size) {
        if (d.blocks.size > count) list.animateScrollToItem(d.blocks.size)
        count = d.blocks.size
    }

    fun delete(i: Int, b: Block) {
        vm.edit { it.copy(blocks = it.blocks - b) }
        scope.launch {
            val r = snack.showSnackbar("Bloque eliminado", "Deshacer", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed)
                vm.edit { it.copy(blocks = it.blocks.toMutableList().apply { add(minOf(i, size), b) }) }
        }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Folio", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                    Button({ pdf.launch("$file.pdf") }, enabled = !vm.busy) { Icon(Ico.pdf, null); Text(" PDF") }
                    Button({ epub.launch("$file.epub") }, enabled = !vm.busy) { Icon(Ico.epub, null); Text(" EPUB") }
                }
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tool(Ico.chapter, "Capítulo", Modifier.weight(1f)) { vm.add(Kind.CHAPTER) }
                    Tool(Ico.text, "Texto", Modifier.weight(1f)) { vm.add(Kind.TEXT) }
                    Tool(Ico.image, "Imagen", Modifier.weight(1f)) { pickImage.launch(onlyImages) }
                }
            }
        }
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), state = list,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field(d.title, "Título del libro") { v -> vm.edit { it.copy(title = v) } }
                        Field(d.author, "Autor") { v -> vm.edit { it.copy(author = v) } }
                        if (d.cover.isNotEmpty()) Picture(d.cover)
                        OutlinedButton({ pickCover.launch(onlyImages) }) {
                            Text(if (d.cover.isEmpty()) "Añadir portada" else "Cambiar portada")
                        }
                    }
                }
            }
            if (d.blocks.isEmpty()) item { Text("Tu libro está en blanco. Añade un capítulo, texto o imagen desde la barra inferior.") }
            itemsIndexed(d.blocks, key = { _, b -> b.id }) { i, b ->
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(12.dp)) {
                        when (b.kind) {
                            Kind.CHAPTER -> Field(b.value, "Título del capítulo") { vm.update(b.id, it) }
                            Kind.TEXT -> Field(b.value, "Texto", lines = 4) { vm.update(b.id, it) }
                            Kind.IMAGE -> Picture(b.value)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            IconButton({ vm.move(i, -1) }, enabled = i > 0) { Icon(Ico.up, "Subir") }
                            IconButton({ vm.move(i, 1) }, enabled = i < d.blocks.lastIndex) { Icon(Ico.down, "Bajar") }
                            IconButton({ delete(i, b) }) { Icon(Ico.trash, "Eliminar") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    FilledTonalButton(onClick, modifier, contentPadding = PaddingValues(8.dp)) {
        Icon(icon, null)
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
private fun Field(value: String, label: String, lines: Int = 1, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = lines == 1, minLines = lines)
}

@Composable
private fun Picture(name: String) {
    val c = LocalContext.current
    val bmp = remember(name) {
        BitmapFactory.decodeFile(File(c.filesDir, name).path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
    }
    bmp?.let { Image(it, null, Modifier.fillMaxWidth().heightIn(max = 220.dp), contentScale = ContentScale.Fit) }
}
