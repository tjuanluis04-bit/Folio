package dev.folio.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.ZipInputStream

private const val START = XmlPullParser.START_TAG
private const val END = XmlPullParser.END_TAG

// TXT/Markdown, DOCX and EPUB (text, headings, images), PDF (pages as images)
fun importDoc(c: Context, uri: Uri): Doc {
    val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Importado.txt"
    val input = { c.contentResolver.openInputStream(uri) ?: error("No se pudo abrir") }
    val blocks = when (name.substringAfterLast('.').lowercase()) {
        "zip" -> return restore(c, unzip(input()))
        "pdf" -> pdfPages(c, uri)
        "docx" -> docx(c, unzip(input()))
        "epub" -> epub(c, unzip(input()))
        "txt", "md" -> input().bufferedReader().use { it.readText() }.split(Regex("\\r?\\n\\s*\\r?\\n"))
            .filter { it.isNotBlank() }.map { Block(Kind.TEXT, it.trim()) }
        else -> error("Formato no soportado")
    }
    return Doc(title = name.substringBeforeLast('.'), blocks = blocks)
}

fun unzip(input: InputStream) = ZipInputStream(input).use { z ->
    generateSequence { z.nextEntry }.associate { it.name to z.readBytes() }
}

private fun walk(data: ByteArray, action: XmlPullParser.(Int) -> Unit) {
    val p = Xml.newPullParser()
    p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true)
    p.setInput(data.inputStream(), null)
    var e = p.next()
    while (e != XmlPullParser.END_DOCUMENT) {
        p.action(e)
        e = p.next()
    }
}

private fun XmlPullParser.attr(n: String) = getAttributeValue(null, n).orEmpty()

private fun image(c: Context, data: ByteArray?): Block? = data?.let {
    runCatching { Block(Kind.IMAGE, keep(c, ImageDecoder.createSource(ByteBuffer.wrap(it)))) }.getOrNull()
}

private fun heading(style: String) = when {
    Regex("(?i)(heading|ttulo|titulo)1|title|ttulo").matches(style) -> Kind.CHAPTER
    Regex("(?i)(heading|ttulo|titulo)[2-9]|subtitle").matches(style) -> Kind.SUBTITLE
    else -> Kind.TEXT
}

private fun docx(c: Context, files: Map<String, ByteArray>): List<Block> {
    val rels = mutableMapOf<String, String>()
    files["word/_rels/document.xml.rels"]?.let { data ->
        walk(data) {
            if (it == START && name == "Relationship") rels[attr("Id")] = "word/" + attr("Target").removePrefix("/word/")
        }
    }
    val out = mutableListOf<Block>()
    val buf = StringBuilder()
    var kind = Kind.TEXT
    walk(files["word/document.xml"] ?: error("DOCX no válido")) { e ->
        if (e == START) {
            when (name) {
                "pStyle" -> kind = heading(attr("val"))
                "numPr" -> buf.append("- ")
                "t" -> buf.append(nextText())
                "br" -> buf.append('\n')
                "blip" -> image(c, files[rels[attr("embed")].orEmpty()])?.let { out.add(it) }
                else -> {}
            }
        } else if (e == END && name == "p") {
            if (buf.toString().removePrefix("- ").isNotBlank()) out.add(Block(kind, buf.toString().trim()))
            buf.clear()
            kind = Kind.TEXT
        }
        Unit
    }
    return out
}

private fun join(base: String, href: String) =
    File(if (base.isEmpty()) href else "$base/$href").normalize().invariantSeparatorsPath

private fun epub(c: Context, files: Map<String, ByteArray>): List<Block> {
    var opf = ""
    walk(files["META-INF/container.xml"] ?: error("EPUB no válido")) {
        if (it == START && name == "rootfile") opf = attr("full-path")
    }
    val items = mutableMapOf<String, String>()
    val spine = mutableListOf<String>()
    walk(files[opf] ?: error("EPUB sin índice")) {
        if (it == START && name == "item") items[attr("id")] = join(opf.substringBeforeLast('/', ""), Uri.decode(attr("href")))
        if (it == START && name == "itemref") spine.add(attr("idref"))
    }
    val tags = mapOf("h1" to Kind.CHAPTER, "h2" to Kind.SUBTITLE, "h3" to Kind.SUBTITLE,
        "p" to Kind.TEXT, "li" to Kind.TEXT, "blockquote" to Kind.QUOTE)
    val out = mutableListOf<Block>()
    val buf = StringBuilder()
    for (id in spine) {
        val path = items[id] ?: continue
        var kind: Kind? = null
        walk(files[path] ?: continue) { e ->
            if (e == START) {
                tags[name]?.let { kind = it }
                if (name == "img" || name == "image") {
                    val src = Uri.decode(attr("src").ifEmpty { attr("href") })
                    image(c, files[join(path.substringBeforeLast('/', ""), src)])?.let { out.add(it) }
                }
            } else if (e == XmlPullParser.TEXT && kind != null) {
                buf.append(text)
            } else if (e == END && name in tags) {
                val clean = buf.toString().replace(Regex("\\s+"), " ").trim()
                if (clean.isNotEmpty()) kind?.let { out.add(Block(it, clean)) }
                buf.clear()
                kind = null
            }
            Unit
        }
    }
    return out
}

private fun pdfPages(c: Context, uri: Uri): List<Block> =
    PdfRenderer(c.contentResolver.openFileDescriptor(uri, "r") ?: error("No se pudo abrir")).use { pdf ->
        List(minOf(pdf.pageCount, 50)) { i ->
            pdf.openPage(i).use { page ->
                val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                val name = "${UUID.randomUUID()}.jpg"
                File(c.filesDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                Block(Kind.IMAGE, name)
            }
        }
    }

// Project backup: the book's JSON plus the photos it uses
fun backup(c: Context, d: Doc, out: OutputStream, tick: (Float) -> Unit = {}) {
    ZipOutputStream(out).use { zip ->
        fun put(name: String, file: File) {
            zip.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        put("book.json", File(books(c), "${currentId(c)}.json"))
        val photos = (d.blocks.filter { it.kind == Kind.IMAGE }.map { it.value } + d.cover)
            .filter { it.isNotEmpty() }.distinct()
        photos.forEachIndexed { i, name ->
            tick(i / photos.size.toFloat())
            put(name, File(c.filesDir, name))
        }
    }
}

private fun restore(c: Context, files: Map<String, ByteArray>): Doc {
    val json = files["book.json"] ?: error("No es un respaldo de Folio")
    // Only flat .jpg names, so a crafted zip cannot write outside the app folder
    files.filterKeys { it.endsWith(".jpg") && '/' !in it }
        .forEach { (name, data) -> File(c.filesDir, name).writeBytes(data) }
    return parse(JSONObject(json.decodeToString()))
}
