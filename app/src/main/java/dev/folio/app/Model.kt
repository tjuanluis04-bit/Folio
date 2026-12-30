package dev.folio.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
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
    IMAGE("Imagen"), SEPARATOR("Separador"), BREAK("Salto de página")
}
data class Block(val kind: Kind, val value: String = "", val width: Float = 1f, val align: Int = 1,
    val id: String = UUID.randomUUID().toString())
data class Style(val page: Int = 0, val landscape: Boolean = false, val margin: Float = 56f, val font: Int = 0,
    val size: Float = 12f, val spacing: Float = 1.3f, val justify: Boolean = false, val quality: Int = 1, val grid: Int = 0)
data class Doc(val title: String = "", val author: String = "", val cover: String = "",
    val blocks: List<Block> = emptyList(), val style: Style = Style())

private fun draft(c: Context) = File(c.filesDir, "draft.json")

private fun parse(o: JSONObject): Doc {
    val a = o.getJSONArray("blocks")
    val s = o.optJSONObject("style") ?: JSONObject()
    return Doc(
        o.getString("title"), o.getString("author"), o.getString("cover"),
        List(a.length()) {
            val b = a.getJSONObject(it)
            Block(Kind.valueOf(b.getString("k")), b.getString("v"), b.optDouble("w", 1.0).toFloat(), b.optInt("a", 1))
        },
        Style(s.optInt("page"), s.optBoolean("land"), s.optDouble("margin", 56.0).toFloat(), s.optInt("font"),
            s.optDouble("size", 12.0).toFloat(), s.optDouble("spacing", 1.3).toFloat(), s.optBoolean("justify"), s.optInt("q", 1), s.optInt("grid"))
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
        a.put(JSONObject().put("k", it.kind.name).put("v", it.value).put("w", it.width.toDouble()).put("a", it.align))
    }
    val s = d.style.run {
        JSONObject().put("page", page).put("land", landscape).put("margin", margin.toDouble()).put("font", font)
            .put("size", size.toDouble()).put("spacing", spacing.toDouble()).put("justify", justify).put("q", quality).put("grid", grid)
    }
    val tmp = File(c.filesDir, "draft.tmp")
    tmp.writeText(JSONObject().put("v", 2).put("title", d.title).put("author", d.author)
        .put("cover", d.cover).put("blocks", a).put("style", s).toString())
    tmp.renameTo(draft(c))
}

// Keeps a good master (max 1800 px, EXIF applied); export quality is chosen later
private fun importImage(c: Context, uri: Uri): String {
    val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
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

    // Keeps a .bak of the closed book; its photos stay on disk
    fun reset() {
        flush()
        val dir = getApplication<Application>().filesDir
        File(dir, "draft.json").copyTo(File(dir, "draft-${System.currentTimeMillis()}.bak"))
        edit { Doc(style = it.style.copy(grid = 0)) }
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

    fun export(uri: Uri, writer: (Context, Doc, OutputStream) -> Unit) = viewModelScope.launch {
        busy = true
        val snapshot = doc
        message = runCatching {
            withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!
                    .use { writer(getApplication(), snapshot, it) }
            }
        }.fold({ "Archivo guardado" }, { "No se pudo exportar: ${it.message}" })
        busy = false
    }
}
