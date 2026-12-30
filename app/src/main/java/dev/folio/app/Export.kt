package dev.folio.app

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.Html
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.*

private val SIZES = listOf(595 to 842, 420 to 595, 612 to 792) // A4, A5, Letter (points)
private val PIXELS = intArrayOf(800, 1200, 1800)
private val QUALITY = intArrayOf(60, 80, 90)

private fun String.xml() = filter { it >= ' ' || it == '\n' || it == '\t' }.toString()
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

// Markdown subset: **bold**, *italic*, [text](url), "- " lists
private fun span(s: String) = s.xml()
    .replace(Regex("""\[([^\]]+)\]\(((?:https?://|mailto:)[^)\s]+)\)"""), "<a href=\"$2\">$1</a>")
    .replace(Regex("""\*\*(.+?)\*\*"""), "<b>$1</b>")
    .replace(Regex("""\*(?=\S)(.+?)(?<=\S)\*"""), "<i>$1</i>")
    .replace(Regex("""~~(.+?)~~"""), "<s>$1</s>")
    .replace(Regex("""==(.+?)=="""), "<span style=\"background-color:#FFF59D\">$1</span>")
    .replace(Regex("""\{(rojo|azul|verde):(.+?)\}""")) {
        val hex = mapOf("rojo" to "#C62828", "azul" to "#1565C0", "verde" to "#2E7D32")[it.groupValues[1]]
        "<span style=\"color:$hex\">${it.groupValues[2]}</span>"
    }

private fun md(s: String): String {
    val out = StringBuilder()
    var list = false
    for (line in s.lines()) {
        val item = line.startsWith("- ") || line.startsWith("* ")
        if (item != list) { out.append(if (item) "<ul>" else "</ul>"); list = item }
        if (item) out.append("<li>${span(line.drop(2))}</li>")
        else if (line.isNotBlank()) out.append("<p>${span(line)}</p>")
    }
    if (list) out.append("</ul>")
    return out.toString()
}

private fun rows(v: String) = v.lines().filter { it.isNotBlank() }
    .map { r -> r.trim().trim('|').split('|').map { it.trim() } }

private fun rich(html: String): CharSequence = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).trimEnd()

// Samples while decoding so a photo is never loaded larger than needed
private fun scaled(c: Context, name: String, max: Int): Bitmap? {
    val path = File(c.filesDir, name).path
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= max) sample *= 2
    val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val k = max.toFloat() / maxOf(b.width, b.height)
    return if (k >= 1f) b else Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
}

fun writePdf(c: Context, d: Doc, out: OutputStream) {
    val s = d.style
    val (a, b) = SIZES[s.page]
    val pw = if (s.landscape) b else a
    val ph = if (s.landscape) a else b
    val m = s.margin
    val width = pw - 2 * m
    val bottom = ph - m
    val face = listOf(Typeface.SERIF, Typeface.SANS_SERIF, Typeface.MONOSPACE)[s.font]
    val pdf = PdfDocument()
    var n = 0
    var page: PdfDocument.Page? = null
    var y = m
    val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.GRAY; textAlign = Paint.Align.CENTER }
    val rule = Paint().apply { color = Color.GRAY; style = Paint.Style.STROKE; strokeWidth = 0.7f }
    fun finish() {
        page?.let { if (n > 1) it.canvas.drawText("$n", pw / 2f, ph - m / 2, small); pdf.finishPage(it) }
        page = null
    }
    fun newPage() {
        finish()
        page = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, ++n).create())
        y = m
    }
    fun canvas() = page!!.canvas
    fun paint(size: Float, type: Int = Typeface.NORMAL) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = Typeface.create(face, type)
        linkColor = Color.BLUE
    }
    fun layout(t: CharSequence, p: TextPaint, w: Float, justify: Boolean = false) =
        StaticLayout.Builder.obtain(t, 0, t.length, p, w.toInt())
            .setLineSpacing(0f, s.spacing)
            .setJustificationMode(if (justify) Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE)
            .build()
    fun text(t: CharSequence, p: TextPaint, indent: Float = 0f, justify: Boolean = s.justify) {
        if (t.isBlank()) return
        val l = layout(t, p, width - indent, justify)
        var first = 0
        while (first < l.lineCount) {
            val top = l.getLineTop(first)
            var last = first
            while (last < l.lineCount && (y + l.getLineBottom(last) - top <= bottom || (y == m && last == first))) last++
            if (last == first) { newPage(); continue }
            val h = l.getLineBottom(last - 1) - top
            val cv = canvas()
            if (indent > 0) cv.drawLine(m + 4, y, m + 4, y + h, rule)
            cv.save()
            cv.translate(m + indent, y - top)
            cv.clipRect(-indent, top.toFloat(), width, (top + h - 1).toFloat())
            l.draw(cv) // draws only the lines inside the clip
            cv.restore()
            y += h
            first = last
        }
        y += s.size
    }
    fun image(name: String, frac: Float, align: Int, maxH: Float) {
        val bmp = scaled(c, name, minOf(PIXELS[s.quality], (width * frac * 3.5f).toInt())) ?: return
        val k = minOf(width * frac / bmp.width, maxH / bmp.height)
        val w = bmp.width * k
        val h = bmp.height * k
        if (y + h > bottom) newPage()
        val x = m + (width - w) * align / 2
        canvas().drawBitmap(bmp, null, RectF(x, y, x + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
        y += h + s.size
    }
    fun table(v: String) {
        val grid = rows(v)
        val cols = grid.maxOfOrNull { it.size } ?: return
        val cw = width / cols
        grid.forEachIndexed { i, r ->
            val p = paint(s.size, if (i == 0) Typeface.BOLD else Typeface.NORMAL)
            val cells = List(cols) { layout(rich(span(r.getOrElse(it) { "" })), p, cw - 8) }
            val h = cells.maxOf { it.height } + 8
            if (y + h > bottom) newPage()
            cells.forEachIndexed { k, l ->
                val x = m + k * cw
                val cv = canvas()
                cv.drawRect(x, y, x + cw, y + h, rule)
                cv.save()
                cv.translate(x + 4, y + 4)
                l.draw(cv)
                cv.restore()
            }
            y += h
        }
        y += s.size
    }

    var slot = 0
    fun cell(name: String) { // album grid: 1, 2, 4 or 6 photos per page
        val cols = if (s.grid < 4) 1 else 2
        val cw = width / cols
        val ch = (bottom - m) / (s.grid / cols)
        val bmp = scaled(c, name, minOf(PIXELS[s.quality], (maxOf(cw, ch) * 2f).toInt())) ?: return
        if (slot == 0 && y > m) newPage()
        val k = minOf((cw - 8) / bmp.width, (ch - 8) / bmp.height)
        val w = bmp.width * k
        val h = bmp.height * k
        val x = m + (slot % cols) * cw + (cw - w) / 2
        val top = m + (slot / cols) * ch + (ch - h) / 2
        canvas().drawBitmap(bmp, null, RectF(x, top, x + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        y = m + (slot / cols + 1) * ch
        slot = (slot + 1) % s.grid
    }

    newPage()
    if (d.cover.isNotEmpty()) image(d.cover, 1f, 1, (bottom - m) * 0.65f) else y = ph * 0.3f
    text(d.title.ifBlank { "Sin título" }, paint(s.size * 2.4f, Typeface.BOLD), justify = false)
    text(d.author, paint(s.size * 1.25f), justify = false)
    if (d.blocks.isNotEmpty()) newPage()
    for (bl in d.blocks) when (bl.kind.also { if (it != Kind.IMAGE) slot = 0 }) {
        Kind.CHAPTER -> {
            if (y > m) newPage()
            text(bl.value, paint(s.size * 1.8f, Typeface.BOLD), justify = false)
        }
        Kind.SUBTITLE -> text(bl.value, paint(s.size * 1.35f, Typeface.BOLD), justify = false)
        Kind.TEXT -> text(rich(md(bl.value)), paint(s.size))
        Kind.QUOTE -> text(rich(md(bl.value)), paint(s.size, Typeface.ITALIC), indent = 20f)
        Kind.TABLE -> table(bl.value)
        Kind.IMAGE -> if (s.grid > 0) cell(bl.value) else image(bl.value, bl.width, bl.align, bottom - m)
        Kind.SEPARATOR -> {
            if (y + 24 > bottom) newPage()
            canvas().drawLine(pw * 0.4f, y + 8, pw * 0.6f, y + 8, rule)
            y += 24
        }
        Kind.BREAK -> { if (y > m) newPage() }
    }
    finish()
    pdf.writeTo(out)
    pdf.close()
}

private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${title.xml()}</title><link rel="stylesheet" href="style.css"/></head><body>$body</body></html>"""

fun writeEpub(c: Context, d: Doc, out: OutputStream) {
    val s = d.style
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
        val face = listOf("serif", "sans-serif", "monospace")[s.font]
        val align = if (s.justify) "justify" else "left"
        txt("OEBPS/style.css", "body{font-family:$face;line-height:${s.spacing}}p{text-align:$align}h1{text-align:center}img{max-width:100%;height:auto}table{border-collapse:collapse;width:100%}td,th{border:1px solid #888;padding:4px}blockquote{border-left:3px solid #888;margin-left:0;padding-left:1em;font-style:italic}")

        val title = d.title.ifBlank { "Sin título" }
        // A null title continues a chapter after a page break and stays out of the index
        val sections = mutableListOf<Pair<String?, StringBuilder>>()
        for (b in d.blocks) {
            if (b.kind == Kind.CHAPTER) sections += b.value.ifBlank { "Capítulo" } to StringBuilder()
            else if (b.kind == Kind.BREAK || sections.isEmpty()) sections += (if (sections.isEmpty()) title else null) to StringBuilder()
            sections.last().second.append(when (b.kind) {
                Kind.CHAPTER -> "<h1>${b.value.xml()}</h1>"
                Kind.SUBTITLE -> "<h2>${b.value.xml()}</h2>"
                Kind.TEXT -> md(b.value)
                Kind.QUOTE -> "<blockquote>${md(b.value)}</blockquote>"
                Kind.TABLE -> rows(b.value).withIndex().joinToString("", "<table>", "</table>") { (i, r) ->
                    val t = if (i == 0) "th" else "td"
                    r.joinToString("", "<tr>", "</tr>") { "<$t>${span(it)}</$t>" }
                }
                Kind.IMAGE -> "<div style=\"text-align:${listOf("left", "center", "right")[b.align]}\"><img src=\"${b.value}\" style=\"width:${(b.width * 100).toInt()}%\" alt=\"\"/></div>"
                Kind.SEPARATOR -> "<hr/>"
                Kind.BREAK -> ""
            })
        }
        val cover = if (d.cover.isEmpty()) "" else "<div><img src=\"${d.cover}\" alt=\"Portada\"/></div>"
        val pages = listOf<Pair<String?, String>>(title to "$cover<h1>${title.xml()}</h1><p>${d.author.xml()}</p>") +
            sections.map { it.first to it.second.toString() }
        pages.forEachIndexed { i, (t, html) -> txt("OEBPS/c$i.xhtml", xhtml(t ?: title, html)) }

        val images = (d.blocks.filter { it.kind == Kind.IMAGE }.map { it.value } + d.cover)
            .filter { it.isNotEmpty() }.distinct()
        images.forEach { name ->
            val bmp = scaled(c, name, PIXELS[s.quality]) ?: error("Falta una imagen")
            zip.putNextEntry(ZipEntry("OEBPS/$name"))
            bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY[s.quality], zip)
            zip.closeEntry()
        }

        txt("OEBPS/nav.xhtml", xhtml(title, "<nav epub:type=\"toc\"><h1>Índice</h1><ol>" +
            pages.indices.filter { pages[it].first != null }
                .joinToString("") { "<li><a href=\"c$it.xhtml\">${pages[it].first.orEmpty().xml()}</a></li>" } + "</ol></nav>"))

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
