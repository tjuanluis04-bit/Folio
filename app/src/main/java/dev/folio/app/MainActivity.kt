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
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val more = icon("M12 5v14M5 12h14")
    val eye = icon("M2 12c5-9 15-9 20 0c-5 9-15 9-20 0zM12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z")
    val tune = icon("M4 7h10M18 7h2M4 17h2M10 17h10M14 5v4M6 15v4")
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
    val zip = rememberLauncherForActivityResult(CreateDocument("application/zip")) { it?.let { u -> vm.export(u, ::backup) } }
    val onlyImages = PickVisualMediaRequest(PickVisualMedia.ImageOnly)
    val file = d.title.ifBlank { "libro" }.replace(Regex("""[\\/:*?"<>|]"""), "_")

    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    val context = LocalContext.current
    LaunchedEffect(vm.saved) {
        vm.saved?.let { uri ->
            val r = snack.showSnackbar("Archivo guardado", "Compartir", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) share(context, uri)
            vm.saved = null
        }
    }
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

    var settings by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    if (settings) SettingsDialog(d.style, { st -> vm.edit { it.copy(style = st) } }) { settings = false }
    if (preview) Preview(d) { preview = false }

    var format by remember { mutableStateOf<Marker?>(null) }
    var zoom by remember { mutableStateOf<String?>(null) }
    var library by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(OpenDocument()) { it?.let { u -> vm.importFile(u); library = false } }
    val pickAlbum = rememberLauncherForActivityResult(PickMultipleVisualMedia(30)) { vm.addAlbum(it) { preview = true } }
    zoom?.let { name -> PhotoViewer(name) { zoom = null } }
    if (library) Library(vm, { importer.launch(arrayOf("*/*")) }) { library = false }

    var epubPreview by remember { mutableStateOf(false) }
    if (epubPreview) EpubPreview(d) { epubPreview = false }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Folio", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                    IconButton({ settings = true }) { Icon(Ico.tune, "Formato") }
                    Menu(listOf("Vista PDF" to { preview = true }, "Vista EPUB" to { epubPreview = true })) { open ->
                        IconButton(open) { Icon(Ico.eye, "Vista previa") }
                    }
                    Menu(listOf("PDF" to { pdf.launch("$file.pdf") }, "EPUB" to { epub.launch("$file.epub") }, "Respaldo .zip" to { zip.launch("$file.zip") })) { open ->
                        Button(open, enabled = !vm.busy) { Icon(Ico.pdf, null); Text(" Exportar") }
                    }
                }
                if (vm.busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator({ vm.progress }, Modifier.weight(1f))
                    TextButton({ vm.cancel() }) { Text("Cancelar") }
                }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                val mark = format
                if (mark != null) FormatBar(mark)
                else
                Row(Modifier.navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tool(Ico.chapter, "Capítulo", Modifier.weight(1f)) { vm.add(Kind.CHAPTER) }
                    Tool(Ico.text, "Texto", Modifier.weight(1f)) { vm.add(Kind.TEXT) }
                    Tool(Ico.image, "Imagen", Modifier.weight(1f)) { pickImage.launch(onlyImages) }
                    Menu(listOf(Kind.SUBTITLE, Kind.QUOTE, Kind.TABLE, Kind.SEPARATOR, Kind.BREAK, Kind.SHAPE, Kind.BOX)
                        .map { k -> k.label to { vm.add(k) } } + ("Álbum de fotos" to { pickAlbum.launch(onlyImages) }), Modifier.weight(1f)) { open ->
                        Tool(Ico.more, "Más", Modifier.fillMaxWidth(), open)
                    }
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
                        Field(d.desc, "Descripción (EPUB)") { v -> vm.edit { it.copy(desc = v) } }
                        Field(d.lang, "Idioma: es, en, fr, pt…") { v -> vm.edit { it.copy(lang = v) } }
                        if (d.cover.isNotEmpty()) Picture(d.cover) { zoom = d.cover }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton({ pickCover.launch(onlyImages) }) { Text(if (d.cover.isEmpty()) "Añadir portada" else "Cambiar") }
                            if (d.cover.isNotEmpty()) TextButton({ vm.edit { it.copy(cover = "") } }) { Text("Quitar") }
                            Spacer(Modifier.weight(1f))
                            TextButton({ library = true }) { Text("Mis libros") }
                        }
                    }
                }
            }
            if (d.blocks.isEmpty()) item { Text("Tu libro está en blanco. Añade un capítulo, texto o imagen desde la barra inferior.") }
            itemsIndexed(d.blocks, key = { _, b -> b.id }) { i, b ->
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Column(Modifier.padding(12.dp)) {
                        when (b.kind) {
                            Kind.CHAPTER, Kind.SUBTITLE -> Field(b.value, b.kind.label) { vm.update(b.id, it) }
                            Kind.TEXT, Kind.QUOTE -> RichField(b.value, b.kind.label, { format = it }) { vm.update(b.id, it) }
                            Kind.TABLE -> {
                                Field(b.value, b.kind.label, 3, "Una fila por línea, celdas separadas por |") { vm.update(b.id, it) }
                                TableTools(b.value) { vm.update(b.id, it) }
                            }
                            Kind.IMAGE -> {
                                Picture(b.value) { zoom = b.value }
                                ImageOptions(b) { vm.replace(it) }
                            }
                            Kind.BOX -> Field(b.value, b.kind.label, 3) { vm.update(b.id, it) }
                            Kind.SHAPE -> {
                                Menu(SHAPES.keys.map { n -> n to { vm.update(b.id, n) } }) { open ->
                                    OutlinedButton(open) { Text(b.value.ifBlank { "Rectángulo" }) }
                                }
                                ImageOptions(b) { vm.replace(it) }
                            }
                            Kind.SEPARATOR, Kind.BREAK -> Text(b.kind.label, Modifier.padding(8.dp))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            val texts = listOf(Kind.TEXT, Kind.QUOTE, Kind.SUBTITLE, Kind.CHAPTER)
                            if (b.kind in texts) Menu(texts.map { k -> k.label to { format = null; vm.replace(b.copy(kind = k)) } }) { open ->
                                TextButton(open) { Text("${b.kind.label} ▾") }
                            }
                            if (b.kind in texts) Menu(
                                listOf("Alineación normal" to 0, "Centrado" to 1, "Derecha" to 2).map { (l, v) -> l to { vm.replace(b.copy(textAlign = v)) } } +
                                    listOf("Fuente del libro" to -1, "Serif" to 0, "Sans" to 1, "Mono" to 2).map { (l, v) -> l to { vm.replace(b.copy(font = v)) } } +
                                    listOf("Letra pequeña" to 0.85f, "Letra normal" to 1f, "Letra grande" to 1.3f, "Letra enorme" to 1.7f).map { (l, v) -> l to { vm.replace(b.copy(scale = v)) } }
                            ) { open -> TextButton(open) { Text("Aa") } }
                            Spacer(Modifier.weight(1f))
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
    FilledTonalButton(onClick, modifier, contentPadding = PaddingValues(4.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun Field(value: String, label: String, lines: Int = 1, hint: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) },
        supportingText = if (hint == null) null else { { Text(hint) } }, singleLine = lines == 1, minLines = lines)
}

@Composable
private fun Picture(name: String, onClick: () -> Unit) {
    val c = LocalContext.current
    // Small thumbnail decoded off the UI thread, so long photo books stay smooth
    val bmp by produceState<ImageBitmap?>(null, name) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(File(c.filesDir, name).path, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp).clickable(onClick = onClick)) {
        bmp?.let { Image(it, "Ver foto", Modifier.fillMaxWidth(), contentScale = ContentScale.Fit) }
    }
}
