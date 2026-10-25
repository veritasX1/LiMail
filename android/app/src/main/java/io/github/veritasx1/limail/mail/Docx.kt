package io.github.veritasx1.limail.mail

import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * Word (DOCX) for the Anhang-Vorschau (card 48c46926): a small reader of our own, without network and without any library
 * – the file is a ZIP with word/document.xml. Paragraphs, headings, bold/italic/underline, lists, tables and the pictures
 * inside become plain, escaped HTML for the closed-off mail view. Macros (vbaProject.bin, .docm) are never read; pictures
 * from outside are never fetched. Twin of docx.py.
 */
object Docx {
    class NotReadable(reason: String) : Exception(reason)

    private const val MAX_XML = 20 * 1024 * 1024        // document.xml – a ZIP bomb stops here
    private const val MAX_PICTURES = 30 * 1024 * 1024   // all pictures together
    private val PICTURES = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
        "bmp" to "image/bmp", "webp" to "image/webp")

    /** A tiny element tree: local name (namespace prefix dropped), attributes by local name, children, text. */
    private class Node(val name: String, val attrs: Map<String, String>) {
        val children = mutableListOf<Node>()
        var text = StringBuilder()
        fun child(n: String) = children.firstOrNull { it.name == n }
        fun all(n: String): Sequence<Node> = sequence { for (c in children) { if (c.name == n) yield(c); yieldAll(c.all(n)) } }
        fun walk(): Sequence<Node> = sequence { yield(this@Node); for (c in children) yieldAll(c.walk()) }
        fun v() = attrs["val"]
    }

    private fun parse(data: ByteArray): Node {
        val head = String(data, 0, minOf(data.size, 4096), Charsets.ISO_8859_1).uppercase()
        if ("<!DOCTYPE" in head || "<!ENTITY" in String(data, Charsets.ISO_8859_1).uppercase()) throw NotReadable("DOCTYPE")
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(data), null)
        val root = Node("#root", emptyMap())
        val stack = ArrayDeque(listOf(root))
        try {
            while (true) {
                when (parser.next()) {
                    XmlPullParser.START_TAG -> {
                        val attrs = (0 until parser.attributeCount).associate { parser.getAttributeName(it).substringAfter(':') to parser.getAttributeValue(it) }
                        val node = Node(parser.name.substringAfter(':'), attrs)
                        stack.last().children += node
                        stack.addLast(node)
                    }
                    XmlPullParser.END_TAG -> stack.removeLast()
                    XmlPullParser.TEXT -> stack.last().text.append(parser.text)
                    XmlPullParser.END_DOCUMENT -> break
                }
            }
        } catch (e: Exception) {
            throw NotReadable(e.message ?: "XML")
        }
        return root.children.firstOrNull() ?: throw NotReadable("leer")
    }

    /** The parts we read – never more than the limits, never vbaProject.bin. */
    private fun entries(data: ByteArray): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        var pictures = 0L
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    val picture = name.startsWith("word/media/")
                    val wanted = name == "word/document.xml" || name == "word/_rels/document.xml.rels" || name == "word/numbering.xml" || picture
                    if (!wanted || entry.isDirectory) continue
                    val limit = if (picture) (MAX_PICTURES - pictures).toInt() else MAX_XML
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        buffer.write(chunk, 0, n)
                        if (buffer.size() > limit) {
                            if (picture) break else throw NotReadable("zu groß")
                        }
                    }
                    if (buffer.size() > limit) continue
                    if (picture) pictures += buffer.size()
                    out[name] = buffer.toByteArray()
                }
            }
        } catch (e: NotReadable) {
            throw e
        } catch (e: Exception) {
            throw NotReadable("kein ZIP")
        }
        return out
    }

    fun toHtml(data: ByteArray): String {
        val files = entries(data)
        val document = files["word/document.xml"] ?: throw NotReadable("kein Word-Dokument")
        val root = parse(document)
        val links = files["word/_rels/document.xml.rels"]?.let { parse(it) }?.all("Relationship")
            ?.associate { (it.attrs["Id"] ?: "") to ((it.attrs["Target"] ?: "") to (it.attrs["TargetMode"] ?: "")) }.orEmpty()
        val numbered = numbered(files["word/numbering.xml"])
        val body = root.child("body") ?: throw NotReadable("leer")
        val out = mutableListOf<String>()
        blocks(body, files, links, numbered, out)
        return out.joinToString("\n")
    }

    private fun numbered(data: ByteArray?): Map<String, Boolean> {
        val root = runCatching { data?.let { parse(it) } }.getOrNull() ?: return emptyMap()
        val abstract = root.all("abstractNum").associate { a ->
            (a.attrs["abstractNumId"] ?: "") to (a.child("lvl")?.child("numFmt")?.v()?.let { it != "bullet" && it != "none" } ?: false)
        }
        return root.all("num").associate { n -> (n.attrs["numId"] ?: "") to (abstract[n.child("abstractNumId")?.v()] ?: false) }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun blocks(parent: Node, files: Map<String, ByteArray>, links: Map<String, Pair<String, String>>, numbered: Map<String, Boolean>,
                       out: MutableList<String>) {
        var openList: String? = null
        fun close() { openList?.let { out += "</$it>" }; openList = null }
        for (child in parent.children) {
            when (child.name) {
                "p" -> {
                    val ppr = child.child("pPr")
                    val style = ppr?.child("pStyle")?.v()?.lowercase().orEmpty()
                    val num = ppr?.child("numPr")?.let { it.child("numId")?.v() ?: "0" }
                    val inner = runs(child, files, links)
                    if (num != null && num != "0") {
                        val kind = if (numbered[num] == true) "ol" else "ul"
                        if (openList != kind) { close(); out += "<$kind>"; openList = kind }
                        out += "<li>$inner</li>"
                        continue
                    }
                    close()
                    val heading = Regex("(?:heading|berschrift|titre)\\s*(\\d)").find(style)
                    out += when {
                        style == "title" || style == "titel" -> "<h1>$inner</h1>"
                        heading != null -> heading.groupValues[1].toInt().coerceIn(1, 6).let { "<h$it>$inner</h$it>" }
                        else -> "<p>${inner.ifEmpty { "&nbsp;" }}</p>"
                    }
                }
                "tbl" -> {
                    close()
                    out += "<table>"
                    for (row in child.all("tr")) {
                        out += "<tr>"
                        for (cell in row.children.filter { it.name == "tc" }) {
                            val cellOut = mutableListOf<String>()
                            blocks(cell, files, links, numbered, cellOut)
                            out += "<td>" + cellOut.joinToString("") + "</td>"
                        }
                        out += "</tr>"
                    }
                    out += "</table>"
                }
                "sdt" -> child.child("sdtContent")?.let { blocks(it, files, links, numbered, out) }
            }
        }
        close()
    }

    private fun on(node: Node?) = node != null && node.v() !in setOf("0", "false", "off")

    private fun runs(paragraph: Node, files: Map<String, ByteArray>, links: Map<String, Pair<String, String>>): String {
        val parts = StringBuilder()
        for (run in paragraph.walk().filter { it.name == "r" }) {
            val rpr = run.child("rPr")
            var piece = run.children.joinToString("") { item ->
                when (item.name) {
                    "t" -> esc(item.text.toString())
                    "tab" -> "&emsp;"
                    "br", "cr" -> "<br>"
                    "drawing" -> picture(item, files, links)
                    else -> ""
                }
            }
            if (piece.isNotEmpty() && rpr != null) {
                if (on(rpr.child("b"))) piece = "<b>$piece</b>"
                if (on(rpr.child("i"))) piece = "<i>$piece</i>"
                rpr.child("u")?.let { if (it.v() != "none") piece = "<u>$piece</u>" }
                if (on(rpr.child("strike"))) piece = "<s>$piece</s>"
            }
            parts.append(piece)
        }
        return parts.toString()
    }

    private fun picture(drawing: Node, files: Map<String, ByteArray>, links: Map<String, Pair<String, String>>): String {
        val blip = drawing.walk().firstOrNull { it.name == "blip" } ?: return ""
        val (target, mode) = links[blip.attrs["embed"]] ?: return ""
        if (target.isEmpty() || mode.equals("external", ignoreCase = true)) return ""   // never anything from the network
        val name = (if (target.startsWith("word/")) target else "word/" + target.trimStart('/')).replace(Regex("[^/]+/\\.\\./"), "")
        val kind = PICTURES[name.substringAfterLast('.').lowercase()] ?: return ""
        val bytes = files[name] ?: return ""
        return "<img src=\"data:$kind;base64,${Base64.getEncoder().encodeToString(bytes)}\" alt=\"\">"
    }

    /** A whole page for the closed-off view: calm typography, the note on top. */
    fun page(body: String, note: String, dark: Boolean): String {
        val (fg, bg, line) = if (dark) Triple("#f5f5f7", "#000", "#48484a") else Triple("#1d1d1f", "#fff", "#d2d2d7")
        return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\"><style>" +
            "body{font-family:sans-serif;font-size:17px;line-height:1.45;margin:0;padding:12px 16px 24px;color:$fg;background:$bg;overflow-wrap:anywhere}" +
            "img{max-width:100%;height:auto}table{border-collapse:collapse;margin:8px 0;max-width:100%}td{border:1px solid $line;padding:4px 8px;" +
            "vertical-align:top}td p{margin:0}.note{font-size:13px;color:#8e8e93;margin-bottom:14px}</style></head><body>" +
            "<div class=\"note\">${esc(note)}</div>$body</body></html>"
    }
}
