package dev.folio.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.UUID

enum class Kind(val label: String) {
    CHAPTER("Capítulo"), SUBTITLE("Subtítulo"), TEXT("Texto"), QUOTE("Cita"), TABLE("Tabla"),
    IMAGE("Imagen"), SEPARATOR("Separador"), BREAK("Salto de página"), SHAPE("Figura"), BOX("Cuadro de texto")
}
data class Block(val kind: Kind, val value: String = "", val width: Float = 1f, val align: Int = 1,
    val id: String = UUID.randomUUID().toString(), val textAlign: Int = 0, val font: Int = -1, val scale: Float = 1f)
data class Style(val page: Int = 0, val landscape: Boolean = false, val margin: Float = 56f, val font: Int = 0,
    val size: Float = 12f, val spacing: Float = 1.3f, val justify: Boolean = false, val quality: Int = 1, val grid: Int = 0, val index: Boolean = false, val paper: Int = 0, val ink: Int = 0, val header: String = "", val footer: String = "", val pages: String = "")
data class Doc(val title: String = "", val author: String = "", val cover: String = "",
    val blocks: List<Block> = emptyList(), val style: Style = Style(), val lang: String = "es", val desc: String = "")

private fun prefs(c: Context) = c.getSharedPreferences("folio", Context.MODE_PRIVATE)
fun books(c: Context) = File(c.filesDir, "books").apply { mkdirs() }
fun select(c: Context, id: String) = prefs(c).edit().putString("id", id).apply()
// Id of the open book; the first run moves the old single draft into the library
fun currentId(c: Context): String = prefs(c).getString("id", null) ?: UUID.randomUUID().toString().also {
    select(c, it)
    File(c.filesDir, "draft.json").renameTo(File(books(c), "$it.json"))
}
private fun draft(c: Context) = File(books(c), "${currentId(c)}.json")

data class Book(val id: String, val title: String, val modified: Long)
val TEMPLATES = listOf(
    "En blanco" to Doc(),
    "Novela" to Doc(blocks = listOf(Block(Kind.CHAPTER, "Capítulo 1"), Block(Kind.TEXT), Block(Kind.CHAPTER, "Capítulo 2"), Block(Kind.TEXT))),
    "Recetario" to Doc(blocks = listOf(Block(Kind.CHAPTER, "Mi receta"), Block(Kind.SUBTITLE, "Ingredientes"), Block(Kind.TEXT, "- "), Block(Kind.SUBTITLE, "Preparación"), Block(Kind.TEXT, "1. "))),
    "Informe" to Doc(blocks = listOf(Block(Kind.CHAPTER, "Resumen"), Block(Kind.TEXT), Block(Kind.CHAPTER, "Datos"), Block(Kind.TABLE, "Concepto | Valor"), Block(Kind.CHAPTER, "Conclusiones"), Block(Kind.TEXT)))
)

fun parse(o: JSONObject): Doc {
    val a = o.getJSONArray("blocks")
    val s = o.optJSONObject("style") ?: JSONObject()
    return Doc(
        o.getString("title"), o.getString("author"), o.getString("cover"),
        List(a.length()) {
            val b = a.getJSONObject(it)
            Block(Kind.valueOf(b.getString("k")), b.getString("v"), b.optDouble("w", 1.0).toFloat(), b.optInt("a", 1), textAlign = b.optInt("t"), font = b.optInt("f", -1), scale = b.optDouble("z", 1.0).toFloat())
        },
        Style(s.optInt("page"), s.optBoolean("land"), s.optDouble("margin", 56.0).toFloat(), s.optInt("font"),
            s.optDouble("size", 12.0).toFloat(), s.optDouble("spacing", 1.3).toFloat(), s.optBoolean("justify"), s.optInt("q", 1), s.optInt("grid"), s.optBoolean("index"), s.optInt("paper"), s.optInt("ink"), s.optString("header"), s.optString("footer"), s.optString("pages")),
        o.optString("lang", "es"), o.optString("desc")
    )
}

// Never overwrites a draft without keeping a copy: old format -> draft-v1.bak, unreadable -> draft-<time>.bak
fun load(c: Context): Pair<Doc, String?> {
    val f = draft(c)
    if (!f.exists()) return Doc() to null
    return runCatching {
        val o = JSONObject(f.readText())
        if (!o.has("v")) f.copyTo(File(c.filesDir, "draft-v1.bak"), overwrite = true)
        parse(o) to null
    }.getOrElse {
        f.copyTo(File(c.filesDir, "draft-${System.currentTimeMillis()}.bak"), overwrite = true)
        Doc() to "No se pudo leer el borrador; se guardó una copia"
    }
}

fun save(c: Context, d: Doc) {
    val a = JSONArray()
    d.blocks.forEach {
        a.put(JSONObject().put("k", it.kind.name).put("v", it.value).put("w", it.width.toDouble()).put("a", it.align).put("t", it.textAlign).put("f", it.font).put("z", it.scale.toDouble()))
    }
    val s = d.style.run {
        JSONObject().put("page", page).put("land", landscape).put("margin", margin.toDouble()).put("font", font)
            .put("size", size.toDouble()).put("spacing", spacing.toDouble()).put("justify", justify).put("q", quality).put("grid", grid).put("index", index).put("paper", paper).put("ink", ink).put("header", header).put("footer", footer).put("pages", pages)
    }
    val tmp = File(c.filesDir, "draft.tmp")
    tmp.writeText(JSONObject().put("v", 2).put("lang", d.lang).put("desc", d.desc).put("title", d.title).put("author", d.author)
        .put("cover", d.cover).put("blocks", a).put("style", s).toString())
    tmp.renameTo(draft(c))
}

// Keeps a good master (max 1800 px, EXIF applied); export quality is chosen later
private fun importImage(c: Context, uri: Uri) = keep(c, ImageDecoder.createSource(c.contentResolver, uri))

fun keep(c: Context, source: ImageDecoder.Source): String {
    val src = ImageDecoder.decodeBitmap(source) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val s = info.size
        val max = maxOf(s.width, s.height)
        if (max > 1800) d.setTargetSize(maxOf(1, s.width * 1800 / max), maxOf(1, s.height * 1800 / max))
    }
    val flat = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(src, 0f, 0f, null) }
    val name = "${UUID.randomUUID()}.jpg"
    File(c.filesDir, name).outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    return name
}

class Vm(app: Application) : AndroidViewModel(app) {
    private val loaded = load(app)
    var doc by mutableStateOf(loaded.first)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf(loaded.second)
    private var saving: Job? = null

    fun edit(f: (Doc) -> Doc) {
        doc = f(doc)
        saving?.cancel()
        saving = viewModelScope.launch { delay(300); flush() }
    }
    fun flush() = save(getApplication(), doc)
    fun add(k: Kind) = edit { it.copy(blocks = it.blocks + Block(k)) }
    fun replace(b: Block) = edit { d -> d.copy(blocks = d.blocks.map { if (it.id == b.id) b else it }) }
    fun update(id: String, v: String) = edit { d -> d.copy(blocks = d.blocks.map { if (it.id == id) it.copy(value = v) else it }) }
    fun move(i: Int, by: Int) = edit { it.copy(blocks = it.blocks.toMutableList().apply { add(i + by, removeAt(i)) }) }

    fun addImage(uri: Uri, cover: Boolean) = viewModelScope.launch {
        runCatching { withContext(Dispatchers.IO) { importImage(getApplication(), uri) } }
            .onSuccess { n -> edit { if (cover) it.copy(cover = n) else it.copy(blocks = it.blocks + Block(Kind.IMAGE, n)) } }
            .onFailure { message = "No se pudo leer la imagen" }
    }

    var saved by mutableStateOf<Uri?>(null)

    // Saves the open book, then switches to another one or starts from a template
    fun open(id: String = UUID.randomUUID().toString(), template: Doc? = null) {
        saving?.cancel()
        flush()
        val app = getApplication<Application>()
        select(app, id)
        if (template == null) {
            val r = load(app)
            doc = r.first
            message = r.second
        } else {
            // Fresh block ids, so the UI never reuses text from another book
            doc = template.copy(blocks = template.blocks.map { it.copy(id = UUID.randomUUID().toString()) })
            flush()
        }
    }
    private fun file(id: String) = File(books(getApplication()), "$id.json")
    private fun retitle(from: File, to: File, title: (String) -> String) {
        val o = JSONObject(from.readText())
        to.writeText(o.put("title", title(o.optString("title"))).toString())
    }
    fun list(): List<Book> {
        flush()
        return books(getApplication()).listFiles().orEmpty().map { f ->
            val title = runCatching { JSONObject(f.readText()).optString("title") }.getOrDefault("")
            Book(f.nameWithoutExtension, title.ifBlank { "Sin título" }, f.lastModified())
        }.sortedByDescending { it.modified }
    }
    fun rename(id: String, title: String) {
        if (id == currentId(getApplication())) {
            edit { it.copy(title = title) }
            flush()
        } else retitle(file(id), file(id)) { title }
    }
    fun duplicate(id: String) {
        flush()
        retitle(file(id), file(UUID.randomUUID().toString())) { "$it (copia)" }
    }
    fun delete(id: String) {
        if (id == currentId(getApplication())) open(template = Doc())
        file(id).delete()
    }
    fun importFile(uri: Uri) = viewModelScope.launch {
        message = "Importando…"
        runCatching { withContext(Dispatchers.IO) { importDoc(getApplication(), uri) } }
            .onSuccess { open(template = it); message = "Importado" }
            .onFailure { message = "No se pudo importar: ${it.message}" }
    }

    fun addAlbum(uris: List<Uri>, done: () -> Unit) = viewModelScope.launch {
        var failed = 0
        for (uri in uris) runCatching { withContext(Dispatchers.IO) { importImage(getApplication(), uri) } }
            .onSuccess { n -> edit { it.copy(blocks = it.blocks + Block(Kind.IMAGE, n)) } }
            .onFailure { failed++ }
        if (failed > 0) message = "No se pudieron leer $failed fotos"
        if (uris.size > failed) {
            edit { it.copy(style = it.style.copy(grid = 4)) }
            done()
        }
    }

    var progress by mutableStateOf(0f)
        private set
    private var job: Job? = null
    fun cancel() { job?.cancel() }

    fun export(uri: Uri, writer: (Context, Doc, OutputStream, (Float) -> Unit) -> Unit) {
        job = viewModelScope.launch {
            busy = true
            progress = 0f
            val snapshot = doc
            val app = getApplication<Application>()
            try {
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                        writer(app, snapshot, out) { p -> ensureActive(); progress = p }
                    }
                    ensureActive()
                }
                saved = uri
            } catch (e: Throwable) {
                // Never leave a half-written file behind
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
                message = if (e is CancellationException) "Exportación cancelada" else "No se pudo exportar: ${e.message}"
            } finally {
                busy = false
            }
        }
    }
}
