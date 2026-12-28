package dev.folio.app

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.*

private const val W = 595 // A4 in points
private const val H = 842
private const val M = 56f

fun writePdf(c: Context, d: Doc, out: OutputStream) {
    val pdf = PdfDocument()
    var n = 0
    var page: PdfDocument.Page? = null
    var y = M
    val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.GRAY; textAlign = Paint.Align.CENTER }
    fun finish() {
        page?.let { it.canvas.drawText("$n", W / 2f, H - 28f, small); pdf.finishPage(it) }
        page = null
    }
    fun newPage() {
        finish()
        page = pdf.startPage(PdfDocument.PageInfo.Builder(W, H, ++n).create())
        y = M
    }
    fun paint(size: Float, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = Typeface.create(Typeface.SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
    fun text(s: String, p: TextPaint) {
        if (s.isBlank()) return
        val l = StaticLayout.Builder.obtain(s, 0, s.length, p, (W - 2 * M).toInt()).setLineSpacing(0f, 1.3f).build()
        for (i in 0 until l.lineCount) {
            val h = l.getLineBottom(i) - l.getLineTop(i)
            if (y + h > H - M) newPage()
            page!!.canvas.drawText(s, l.getLineStart(i), l.getLineVisibleEnd(i), M, y + l.getLineBaseline(i) - l.getLineTop(i), p)
            y += h
        }
        y += 12f
    }
    fun image(name: String, maxH: Float) {
        val b = BitmapFactory.decodeFile(File(c.filesDir, name).path) ?: return
        val k = minOf((W - 2 * M) / b.width, maxH / b.height)
        val w = b.width * k
        val h = b.height * k
        if (y + h > H - M) newPage()
        val x = (W - w) / 2
        page!!.canvas.drawBitmap(b, null, RectF(x, y, x + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
        y += h + 16f
    }
    newPage()
    if (d.cover.isNotEmpty()) image(d.cover, 480f) else y = 260f
    text(d.title.ifBlank { "Sin título" }, paint(30f, true))
    text(d.author, paint(15f))
    if (d.blocks.isNotEmpty()) newPage()
    d.blocks.forEachIndexed { i, b ->
        when (b.kind) {
            Kind.CHAPTER -> { if (i > 0 && y > M) newPage(); text(b.value, paint(22f, true)) }
            Kind.TEXT -> text(b.value, paint(12f))
            Kind.IMAGE -> image(b.value, H - 2 * M)
        }
    }
    finish()
    pdf.writeTo(out)
    pdf.close()
}

private fun String.xml() = filter { it >= ' ' || it == '\n' || it == '\t' }.toString()
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${title.xml()}</title><link rel="stylesheet" href="style.css"/></head><body>$body</body></html>"""

fun writeEpub(c: Context, d: Doc, out: OutputStream) {
    ZipOutputStream(out).use { zip ->
        fun put(name: String, data: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
        fun txt(name: String, data: String) = put(name, data.toByteArray())

        // EPUB requires "mimetype" first and uncompressed
        val mime = "application/epub+zip".toByteArray()
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = mime.size.toLong()
            compressedSize = mime.size.toLong()
            crc = CRC32().apply { update(mime, 0, mime.size) }.value
        })
        zip.write(mime)
        zip.closeEntry()
        txt("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        txt("OEBPS/style.css", "body{font-family:serif;line-height:1.5}h1{text-align:center}img{max-width:100%;height:auto;display:block;margin:1em auto}p{white-space:pre-wrap}")

        val title = d.title.ifBlank { "Sin título" }
        val chapters = mutableListOf<Pair<String, StringBuilder>>()
        var body = StringBuilder()
        d.blocks.forEach { b ->
            if (b.kind == Kind.CHAPTER || chapters.isEmpty()) {
                body = StringBuilder()
                chapters += (if (b.kind == Kind.CHAPTER) b.value.ifBlank { "Capítulo" } else title) to body
            }
            when (b.kind) {
                Kind.CHAPTER -> body.append("<h1>${b.value.xml()}</h1>")
                Kind.TEXT -> body.append("<p>${b.value.xml()}</p>")
                Kind.IMAGE -> body.append("<div><img src=\"${b.value}\" alt=\"\"/></div>")
            }
        }
        val cover = if (d.cover.isEmpty()) "" else "<div><img src=\"${d.cover}\" alt=\"Portada\"/></div>"
        val pages = listOf(title to "$cover<h1>${title.xml()}</h1><p>${d.author.xml()}</p>") +
            chapters.map { it.first to it.second.toString() }
        pages.forEachIndexed { i, (t, html) -> txt("OEBPS/c$i.xhtml", xhtml(t, html)) }

        val images = (d.blocks.filter { it.kind == Kind.IMAGE }.map { it.value } + d.cover)
            .filter { it.isNotEmpty() }.distinct()
        images.forEach { put("OEBPS/$it", File(c.filesDir, it).readBytes()) }

        txt("OEBPS/nav.xhtml", xhtml(title, "<nav epub:type=\"toc\"><h1>Índice</h1><ol>" +
            pages.indices.joinToString("") { "<li><a href=\"c$it.xhtml\">${pages[it].first.xml()}</a></li>" } + "</ol></nav>"))

        val items = pages.indices.joinToString("") { "<item id=\"c$it\" href=\"c$it.xhtml\" media-type=\"application/xhtml+xml\"/>" } +
            images.withIndex().joinToString("") { (i, f) ->
                val props = if (f == d.cover) " properties=\"cover-image\"" else ""
                "<item id=\"i$i\" href=\"$f\" media-type=\"image/jpeg\"$props/>"
            }
        val spine = pages.indices.joinToString("") { "<itemref idref=\"c$it\"/>" }
        txt("OEBPS/content.opf", """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:${UUID.randomUUID()}</dc:identifier><dc:title>${title.xml()}</dc:title><dc:language>es</dc:language><dc:creator>${d.author.ifBlank { "Anónimo" }.xml()}</dc:creator><meta property="dcterms:modified">${Instant.now().truncatedTo(ChronoUnit.SECONDS)}</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="css" href="style.css" media-type="text/css"/>$items</manifest><spine>$spine</spine></package>""")
    }
}
