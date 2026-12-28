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

enum class Kind { CHAPTER, TEXT, IMAGE }
data class Block(val kind: Kind, val value: String = "", val id: String = UUID.randomUUID().toString())
data class Doc(val title: String = "", val author: String = "", val cover: String = "", val blocks: List<Block> = emptyList())

private fun draft(c: Context) = File(c.filesDir, "draft.json")

fun load(c: Context): Doc = runCatching {
    val o = JSONObject(draft(c).readText())
    val a = o.getJSONArray("blocks")
    Doc(o.getString("title"), o.getString("author"), o.getString("cover"), List(a.length()) {
        val b = a.getJSONObject(it)
        Block(Kind.valueOf(b.getString("k")), b.getString("v"))
    })
}.getOrDefault(Doc())

fun save(c: Context, d: Doc) {
    val a = JSONArray()
    d.blocks.forEach { a.put(JSONObject().put("k", it.kind.name).put("v", it.value)) }
    val tmp = File(c.filesDir, "draft.tmp")
    tmp.writeText(JSONObject().put("title", d.title).put("author", d.author).put("cover", d.cover).put("blocks", a).toString())
    tmp.renameTo(draft(c))
}

// Re-encodes to JPEG (max 1400 px, EXIF rotation applied, transparency on white)
private fun importImage(c: Context, uri: Uri): String {
    val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val s = info.size
        val max = maxOf(s.width, s.height)
        if (max > 1400) d.setTargetSize(maxOf(1, s.width * 1400 / max), maxOf(1, s.height * 1400 / max))
    }
    val flat = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(src, 0f, 0f, null) }
    val name = "${UUID.randomUUID()}.jpg"
    File(c.filesDir, name).outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    return name
}

class Vm(app: Application) : AndroidViewModel(app) {
    var doc by mutableStateOf(load(app))
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    private var saving: Job? = null

    fun edit(f: (Doc) -> Doc) {
        doc = f(doc)
        saving?.cancel()
        saving = viewModelScope.launch { delay(300); flush() }
    }
    fun flush() = save(getApplication(), doc)
    fun add(k: Kind) = edit { it.copy(blocks = it.blocks + Block(k)) }
    fun update(id: String, v: String) = edit { d -> d.copy(blocks = d.blocks.map { if (it.id == id) it.copy(value = v) else it }) }
    fun move(i: Int, by: Int) = edit { it.copy(blocks = it.blocks.toMutableList().apply { add(i + by, removeAt(i)) }) }

    fun addImage(uri: Uri, cover: Boolean) = viewModelScope.launch {
        runCatching { withContext(Dispatchers.IO) { importImage(getApplication(), uri) } }
            .onSuccess { n -> edit { if (cover) it.copy(cover = n) else it.copy(blocks = it.blocks + Block(Kind.IMAGE, n)) } }
            .onFailure { message = "No se pudo leer la imagen" }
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
