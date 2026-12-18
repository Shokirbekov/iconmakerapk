package app.mtzicon

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Pure Kotlin/JVM logic (no Android classes) so it can be tested on a PC.
 * Colors are packed RGB ints (0xRRGGBB); pixels are straight-alpha ARGB ints.
 *
 * Every icon in the template is a strict two-tone image: each pixel lies on the
 * line between a TILE color (BlackColor in transform_config.xml) and a GLYPH
 * color (WhiteColor). We find where each pixel sits on that line (0..1) and
 * redraw it on the line between the new tile and glyph colors. Alpha is kept.
 */

const val WALLPAPER_HOME = "wallpaper/default_wallpaper.jpg"
const val WALLPAPER_LOCK = "wallpaper/default_lock_wallpaper.jpg"
const val TEMPLATE_TILE_V = 0.26f

class MtzException(message: String) : Exception(message)

class Img(val w: Int, val h: Int, val px: IntArray)

interface PngCodec {
    fun decode(bytes: ByteArray): Img
    fun encode(img: Img): ByteArray
}

class Entry(val name: String, val isDir: Boolean, val method: Int, val data: ByteArray)

// ----------------------------------------------------------------------------
// Color helpers
// ----------------------------------------------------------------------------
fun hexToRgb(hex: String): Int {
    val h = hex.trim().removePrefix("#")
    if (h.length != 6) throw MtzException("Color must look like #RRGGBB")
    return h.toIntOrNull(16) ?: throw MtzException("Color must look like #RRGGBB")
}

fun rgbToHex(rgb: Int): String = "#%06X".format(rgb and 0xFFFFFF)

private fun clamp(x: Float, lo: Float, hi: Float) = max(lo, min(hi, x))

/** Returns floatArrayOf(h, s, v), all in 0..1. */
fun rgbToHsv(rgb: Int): FloatArray {
    val r = ((rgb shr 16) and 255) / 255f
    val g = ((rgb shr 8) and 255) / 255f
    val b = (rgb and 255) / 255f
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val d = mx - mn
    val s = if (mx == 0f) 0f else d / mx
    var h = when {
        d == 0f -> 0f
        mx == r -> ((g - b) / d) % 6f
        mx == g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    }
    h /= 6f
    if (h < 0f) h += 1f
    return floatArrayOf(h, s, mx)
}

fun hsvToRgb(h: Float, s: Float, v: Float): Int {
    val hh = ((h % 1f) + 1f) % 1f * 6f
    val i = hh.toInt()
    val f = hh - i
    val p = v * (1 - s)
    val q = v * (1 - s * f)
    val t = v * (1 - s * (1 - f))
    val (r, g, b) = when (i % 6) {
        0 -> Triple(v, t, p)
        1 -> Triple(q, v, p)
        2 -> Triple(p, v, t)
        3 -> Triple(p, q, v)
        4 -> Triple(t, p, v)
        else -> Triple(v, p, q)
    }
    return ((r * 255).roundToInt() shl 16) or ((g * 255).roundToInt() shl 8) or (b * 255).roundToInt()
}

/**
 * One main color -> (tile, glyph). Mirrors the template: a dark rich tile and a
 * light pastel glyph of the same hue. `invert` gives light tile + dark glyph.
 */
fun derivePalette(rgb: Int, tileV: Float = TEMPLATE_TILE_V, invert: Boolean = false): Pair<Int, Int> {
    val (h, s, _) = rgbToHsv(rgb).let { Triple(it[0], it[1], it[2]) }
    val tileS = if (s < 0.12f) s else clamp(s, 0.20f, 0.85f)
    val glyphS = clamp(0.51f * s, if (s < 0.12f) 0f else 0.08f, 0.32f)
    val dark = hsvToRgb(h, tileS, clamp(tileV, 0.08f, 0.70f))
    val light = hsvToRgb(h, glyphS, 0.98f)
    return if (invert) Pair(light, dark) else Pair(dark, light)
}

// ----------------------------------------------------------------------------
// Dominant color
// ----------------------------------------------------------------------------
private fun kmeans(x: Array<FloatArray>, k0: Int, iters: Int = 20, seed: Long = 0): Pair<Array<FloatArray>, IntArray> {
    val rnd = Random(seed)
    val n = x.size
    val k = max(1, min(k0, n))
    val centers = ArrayList<FloatArray>()
    centers.add(x[rnd.nextInt(n)].copyOf())
    val dist = DoubleArray(n)
    while (centers.size < k) {
        var total = 0.0
        for (i in 0 until n) {
            var best = Double.MAX_VALUE
            for (c in centers) {
                val d = sq(x[i], c)
                if (d < best) best = d
            }
            dist[i] = best
            total += best
        }
        if (total <= 0.0) break
        var r = rnd.nextDouble() * total
        var pick = n - 1
        for (i in 0 until n) {
            r -= dist[i]
            if (r <= 0.0) { pick = i; break }
        }
        centers.add(x[pick].copyOf())
    }
    val c = centers.toTypedArray()
    val lab = IntArray(n)
    repeat(iters) {
        for (i in 0 until n) {
            var best = Double.MAX_VALUE
            var bj = 0
            for (j in c.indices) {
                val d = sq(x[i], c[j])
                if (d < best) { best = d; bj = j }
            }
            lab[i] = bj
        }
        val sum = Array(c.size) { DoubleArray(3) }
        val cnt = IntArray(c.size)
        for (i in 0 until n) {
            val j = lab[i]
            cnt[j]++
            for (d in 0..2) sum[j][d] += x[i][d].toDouble()
        }
        for (j in c.indices) if (cnt[j] > 0) for (d in 0..2) c[j][d] = (sum[j][d] / cnt[j]).toFloat()
    }
    val counts = IntArray(c.size)
    for (l in lab) counts[l]++
    return Pair(c, counts)
}

private fun sq(a: FloatArray, b: FloatArray): Double {
    val d0 = (a[0] - b[0]).toDouble()
    val d1 = (a[1] - b[1]).toDouble()
    val d2 = (a[2] - b[2]).toDouble()
    return d0 * d0 + d1 * d1 + d2 * d2
}

/**
 * Returns the main colors of a picture (packed RGB), biggest group first.
 * Near-black, near-white and gray pixels are ignored so the result is a real
 * accent color; if nothing is left (e.g. a gray picture) everything is used.
 * Pass a small (~200 px) version of the picture.
 */
fun extractPalette(pixels: IntArray, k: Int = 6): List<Pair<Int, Float>> {
    fun sv(p: Int): Pair<Float, Float> {
        val mx = max((p shr 16) and 255, max((p shr 8) and 255, p and 255))
        val mn = min((p shr 16) and 255, min((p shr 8) and 255, p and 255))
        return Pair(if (mx == 0) 0f else (mx - mn).toFloat() / mx, mx / 255f)
    }
    var sel = pixels.filter { p ->
        val (s, v) = sv(p)
        s >= 0.18f && v >= 0.18f && !(v > 0.92f && s < 0.30f)
    }
    if (sel.size < 0.02 * pixels.size) {
        sel = pixels.filter { sv(it).second >= 0.12f }
        if (sel.isEmpty()) sel = pixels.toList()
    }
    if (sel.isEmpty()) throw MtzException("The picture has no pixels to analyze")
    if (sel.size > 20000) {
        val rnd = Random(1)
        sel = List(20000) { sel[rnd.nextInt(sel.size)] }
    }
    val pts = Array(sel.size) { i ->
        val p = sel[i]
        floatArrayOf(((p shr 16) and 255).toFloat(), ((p shr 8) and 255).toFloat(), (p and 255).toFloat())
    }
    val (centers, counts) = kmeans(pts, k)
    val total = counts.sum().toFloat()
    val out = ArrayList<Pair<Int, Float>>()
    for (i in counts.indices.sortedByDescending { counts[it] }) {
        val share = counts[i] / total
        if (share >= 0.015f || out.isEmpty()) {
            val c = centers[i]
            val rgb = (c[0].roundToInt() shl 16) or (c[1].roundToInt() shl 8) or c[2].roundToInt()
            out.add(Pair(rgb, share))
        }
    }
    return out
}

// ----------------------------------------------------------------------------
// Recoloring
// ----------------------------------------------------------------------------
fun recolorPixels(src: IntArray, srcTile: Int, srcGlyph: Int, newTile: Int, newGlyph: Int): IntArray {
    val tr = ((srcTile shr 16) and 255).toFloat()
    val tg = ((srcTile shr 8) and 255).toFloat()
    val tb = (srcTile and 255).toFloat()
    val dr = ((srcGlyph shr 16) and 255) - tr
    val dg = ((srcGlyph shr 8) and 255) - tg
    val db = (srcGlyph and 255) - tb
    val dd = dr * dr + dg * dg + db * db
    val nr0 = ((newTile shr 16) and 255).toFloat()
    val ng0 = ((newTile shr 8) and 255).toFloat()
    val nb0 = (newTile and 255).toFloat()
    val nr1 = ((newGlyph shr 16) and 255) - nr0
    val ng1 = ((newGlyph shr 8) and 255) - ng0
    val nb1 = (newGlyph and 255) - nb0
    val out = IntArray(src.size)
    for (i in src.indices) {
        val p = src[i]
        val r = ((p shr 16) and 255) - tr
        val g = ((p shr 8) and 255) - tg
        val b = (p and 255) - tb
        var t = (r * dr + g * dg + b * db) / dd
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        val rr = Math.rint((nr0 + t * nr1).toDouble()).toInt().coerceIn(0, 255)
        val gg = Math.rint((ng0 + t * ng1).toDouble()).toInt().coerceIn(0, 255)
        val bb = Math.rint((nb0 + t * nb1).toDouble()).toInt().coerceIn(0, 255)
        out[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
    }
    return out
}

// ----------------------------------------------------------------------------
// Template + MTZ writing
// ----------------------------------------------------------------------------
fun isRecolorable(name: String): Boolean {
    val base = name.substringAfterLast('/').lowercase()
    return name.startsWith("res/") && base.endsWith(".png") && !base.startsWith("icon_mask")
}

private fun isAppIcon(name: String) = isRecolorable(name) && !name.substringAfterLast('/').startsWith("icon_")

private fun readZip(bytes: ByteArray, tmpDir: File): List<Entry> {
    val f = File.createTempFile("mtz", ".zip", tmpDir)
    try {
        f.writeBytes(bytes)
        ZipFile(f).use { z ->
            val list = ArrayList<Entry>()
            val en = z.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                val data = if (e.isDirectory) ByteArray(0) else z.getInputStream(e).use { it.readBytes() }
                list.add(Entry(e.name, e.isDirectory, e.method, data))
            }
            return list
        }
    } catch (e: java.util.zip.ZipException) {
        throw MtzException("That file is not a valid MTZ (zip) archive.")
    } finally {
        f.delete()
    }
}

class Template private constructor(
    val entries: List<Entry>,
    val inner: List<Entry>,
    val srcTile: Int,
    val srcGlyph: Int,
    val title: String,
) {
    val iconCount: Int get() = inner.count { !it.isDir && isAppIcon(it.name) }

    fun file(name: String): ByteArray? = entries.firstOrNull { it.name == name }?.data

    fun previewIcons(): List<ByteArray> {
        val wanted = listOf(
            "com.android.contacts", "com.google.android.youtube", "org.telegram.messenger",
            "com.whatsapp", "com.miui.weather2", "com.miui.calculator", "com.spotify.music",
        )
        val found = ArrayList<ByteArray>()
        for (w in wanted) inner.firstOrNull { !it.isDir && it.name.substringAfterLast('/') == "$w.png" }?.let { found.add(it.data) }
        if (found.size < 4) {
            for (e in inner) {
                if (found.size >= 7) break
                if (!e.isDir && isAppIcon(e.name)) found.add(e.data)
            }
        }
        return found
    }

    companion object {
        fun parse(bytes: ByteArray, tmpDir: File): Template {
            val entries = readZip(bytes, tmpDir)
            val icons = entries.firstOrNull { it.name == "icons" && !it.isDir }
                ?: throw MtzException("This MTZ has no 'icons' file inside, so it is not an icon-pack template.")
            val inner = readZip(icons.data, tmpDir)
            val cfg = inner.firstOrNull { it.name == "transform_config.xml" }?.data?.toString(Charsets.UTF_8) ?: ""
            val black = Regex("name=\"BlackColor\"\\s+value=\"(#[0-9A-Fa-f]{6})\"").find(cfg)
            val white = Regex("name=\"WhiteColor\"\\s+value=\"(#[0-9A-Fa-f]{6})\"").find(cfg)
            if (black == null || white == null) {
                throw MtzException("The template's transform_config.xml has no BlackColor/WhiteColor, so its original icon colors are unknown.")
            }
            val desc = entries.firstOrNull { it.name == "description.xml" }?.data?.toString(Charsets.UTF_8) ?: ""
            val title = Regex("<title><!\\[CDATA\\[(.*?)\\]\\]></title>", RegexOption.DOT_MATCHES_ALL).find(desc)?.groupValues?.get(1) ?: ""
            return Template(entries, inner, hexToRgb(black.groupValues[1]), hexToRgb(white.groupValues[1]), title)
        }
    }
}

fun safeFilename(name: String): String {
    var n = name.replace(Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]"), "").trim()
    if (n.lowercase().endsWith(".mtz")) n = n.dropLast(4)
    n = n.trim().trimEnd('.', ' ')
    return (if (n.isEmpty()) "icons" else n) + ".mtz"
}

private fun cleanTitle(t: String): String {
    val c = t.replace("]]>", "").replace(Regex("[\\u0000-\\u001f]"), "").trim()
    return if (c.isEmpty()) "Icons" else c
}

private fun putEntry(z: ZipOutputStream, name: String, data: ByteArray, stored: Boolean) {
    val e = ZipEntry(name)
    if (stored) {
        e.method = ZipEntry.STORED
        e.size = data.size.toLong()
        e.compressedSize = data.size.toLong()
        e.crc = CRC32().also { it.update(data) }.value
    } else {
        e.method = ZipEntry.DEFLATED
    }
    z.putNextEntry(e)
    z.write(data)
    z.closeEntry()
}

class BuildResult(val icons: Int, val tileHex: String, val glyphHex: String, val wallpaper: Boolean)

/** Writes the new MTZ to [out]. [wallpaperJpeg] must already be cropped to the right size. */
fun buildMtz(
    t: Template, out: OutputStream, tile: Int, glyph: Int, title: String,
    wallpaperJpeg: ByteArray?, setHome: Boolean, setLock: Boolean, codec: PngCodec,
): BuildResult {
    val tileHex = rgbToHex(tile)
    val glyphHex = rgbToHex(glyph)
    val newTitle = cleanTitle(title)

    // 1) inner "icons" archive (all entries stored, like the original)
    var n = 0
    val innerBytes = ByteArrayOutputStream()
    ZipOutputStream(innerBytes).use { zo ->
        for (e in t.inner) {
            if (e.isDir) { putEntry(zo, e.name, ByteArray(0), true); continue }
            var data = e.data
            if (isRecolorable(e.name)) {
                val img = codec.decode(data)
                data = codec.encode(Img(img.w, img.h, recolorPixels(img.px, t.srcTile, t.srcGlyph, tile, glyph)))
                if (isAppIcon(e.name)) n++
            } else if (e.name == "transform_config.xml") {
                var text = data.toString(Charsets.UTF_8)
                for ((key, hex) in listOf("BlackColor" to tileHex, "WhiteColor" to glyphHex)) {
                    text = text.replace(Regex("(name=\"$key\"\\s+value=\")#[0-9A-Fa-f]{6}(\")")) { m ->
                        m.groupValues[1] + hex + m.groupValues[2]
                    }
                }
                data = text.toByteArray(Charsets.UTF_8)
            }
            putEntry(zo, e.name, data, true)
        }
    }

    // 2) description.xml with the new theme name
    var desc = t.file("description.xml")?.toString(Charsets.UTF_8) ?: ""
    if (t.title.isNotEmpty()) desc = desc.replace(t.title, newTitle)

    // 3) wallpapers
    val wall = LinkedHashMap<String, ByteArray>()
    if (wallpaperJpeg != null) {
        if (setHome) wall[WALLPAPER_HOME] = wallpaperJpeg
        if (setLock) wall[WALLPAPER_LOCK] = wallpaperJpeg
    }

    // 4) outer archive
    val seen = HashSet<String>()
    ZipOutputStream(out).use { zf ->
        for (e in t.entries) {
            seen.add(e.name)
            if (e.isDir) { putEntry(zf, e.name, ByteArray(0), true); continue }
            val data = when {
                e.name == "icons" -> innerBytes.toByteArray()
                e.name == "description.xml" -> desc.toByteArray(Charsets.UTF_8)
                wall.containsKey(e.name) -> wall.getValue(e.name)
                else -> e.data
            }
            putEntry(zf, e.name, data, e.method == ZipEntry.STORED)
        }
        val extra = wall.keys.filter { it !in seen }
        if (extra.isNotEmpty() && "wallpaper/" !in seen) putEntry(zf, "wallpaper/", ByteArray(0), true)
        for (name in extra) putEntry(zf, name, wall.getValue(name), false)
    }
    return BuildResult(n, tileHex, glyphHex, wall.isNotEmpty())
}
