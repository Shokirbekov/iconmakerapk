package app.mtzicon

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/** PNG codec backed by Android's BitmapFactory (straight alpha, so edges stay exact). */
object AndroidCodec : PngCodec {
    override fun decode(bytes: ByteArray): Img {
        val o = BitmapFactory.Options()
        o.inPremultiplied = false
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            ?: throw MtzException("Could not decode an icon image")
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return Img(bmp.width, bmp.height, px)
    }

    override fun encode(img: Img): ByteArray {
        val bmp = Bitmap.createBitmap(img.w, img.h, Bitmap.Config.ARGB_8888)
        bmp.isPremultiplied = false
        bmp.setPixels(img.px, 0, img.w, 0, 0, img.w, img.h)
        val bo = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bo)
        return bo.toByteArray()
    }
}

class MainActivity : Activity() {
    private val reqPicture = 1
    private val reqTemplate = 2

    private var template: Template? = null
    private var templateLabel = "built-in (purplelol)"
    private var previewImgs: List<Img> = emptyList()
    private var pictureBytes: ByteArray? = null
    private var pictureName = ""
    private var palette: List<Int> = emptyList()
    private var chosen: Int? = null
    private var nameTouched = false
    private var fileTouched = false
    private var syncing = false
    private var lastSaved: Uri? = null

    private lateinit var templateText: TextView
    private lateinit var thumb: ImageView
    private lateinit var swatches: LinearLayout
    private lateinit var hexInput: EditText
    private lateinit var styleGroup: RadioGroup
    private lateinit var brightness: SeekBar
    private lateinit var preview: ImageView
    private lateinit var colorInfo: TextView
    private lateinit var nameInput: EditText
    private lateinit var fileInput: EditText
    private lateinit var wallCheck: CheckBox
    private lateinit var lockCheck: CheckBox
    private lateinit var generateBtn: Button
    private lateinit var shareBtn: Button
    private lateinit var status: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ UI --
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "MTZ Icon Maker"

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(24))
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        fun lp(top: Int = 8) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }

        fun label(text: String, top: Int = 14): TextView {
            val t = TextView(this)
            t.text = text
            t.textSize = 13f
            t.alpha = 0.7f
            root.addView(t, lp(top))
            return t
        }

        // Template
        label("Template", 0)
        templateText = TextView(this)
        templateText.textSize = 15f
        root.addView(templateText, lp(2))
        root.addView(Button(this).apply {
            text = "Use a different template MTZ"
            setOnClickListener { pick("*/*", reqTemplate) }
        }, lp(4))

        // Picture
        label("Background picture")
        root.addView(Button(this).apply {
            text = "Choose picture"
            setOnClickListener { pick("image/*", reqPicture) }
        }, lp(4))
        thumb = ImageView(this)
        thumb.adjustViewBounds = true
        thumb.maxHeight = dp(180)
        root.addView(thumb, lp(6))

        // Colors
        label("Main color (tap one)")
        swatches = LinearLayout(this)
        swatches.orientation = LinearLayout.HORIZONTAL
        val hs = HorizontalScrollView(this)
        hs.addView(swatches)
        root.addView(hs, lp(4))
        val hexRow = LinearLayout(this)
        hexRow.orientation = LinearLayout.HORIZONTAL
        hexInput = EditText(this)
        hexInput.hint = "#RRGGBB custom color"
        hexInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        hexRow.addView(hexInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hexRow.addView(Button(this).apply {
            text = "Use"
            setOnClickListener { useHex() }
        })
        root.addView(hexRow, lp(2))

        // Style
        label("Style")
        styleGroup = RadioGroup(this)
        styleGroup.orientation = RadioGroup.VERTICAL
        val rDark = RadioButton(this).apply { text = "Dark tile, light glyph (like the template)"; id = View.generateViewId() }
        val rLight = RadioButton(this).apply { text = "Light tile, dark glyph"; id = View.generateViewId() }
        styleGroup.addView(rDark)
        styleGroup.addView(rLight)
        rDark.isChecked = true
        styleGroup.setOnCheckedChangeListener { _, _ -> refresh() }
        root.addView(styleGroup, lp(2))
        label("Tile brightness", 6)
        brightness = SeekBar(this)
        brightness.max = 50 // 0.10 .. 0.60
        brightness.progress = ((TEMPLATE_TILE_V - 0.10f) * 100).toInt()
        brightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { refresh() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(brightness, lp(2))

        // Preview
        label("Preview")
        preview = ImageView(this)
        preview.adjustViewBounds = true
        root.addView(preview, lp(4))
        colorInfo = TextView(this)
        root.addView(colorInfo, lp(2))

        // Names
        label("Theme name")
        nameInput = EditText(this)
        nameInput.setText("My Icons")
        nameInput.setSingleLine()
        root.addView(nameInput, lp(0))
        label("File name (.mtz is added)", 6)
        fileInput = EditText(this)
        fileInput.setText("My Icons")
        fileInput.setSingleLine()
        root.addView(fileInput, lp(0))
        nameInput.addTextChangedListener(watcher {
            if (!syncing) nameTouched = true
            if (!fileTouched) { syncing = true; fileInput.setText(nameInput.text.toString()); syncing = false }
        })
        fileInput.addTextChangedListener(watcher { if (!syncing) fileTouched = true })

        // Wallpaper
        wallCheck = CheckBox(this).apply { text = "Also put the picture into the theme as wallpaper"; isChecked = true }
        lockCheck = CheckBox(this).apply { text = "…and use it as the lock screen wallpaper too"; isChecked = true }
        root.addView(wallCheck, lp(12))
        root.addView(lockCheck, lp(0))

        // Actions
        generateBtn = Button(this).apply {
            text = "Generate MTZ"
            setOnClickListener { generate() }
        }
        root.addView(generateBtn, lp(16))
        shareBtn = Button(this).apply {
            text = "Share / open the MTZ…"
            isEnabled = false
            setOnClickListener { share() }
        }
        root.addView(shareBtn, lp(4))
        status = TextView(this)
        status.gravity = Gravity.START
        root.addView(status, lp(10))

        loadBuiltInTemplate()
    }

    private fun watcher(onChange: () -> Unit) = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { onChange() }
    }

    // ------------------------------------------------------------ templates --
    private fun loadBuiltInTemplate() {
        try {
            setTemplate(assets.open("template.mtz").use { it.readBytes() }, "built-in (purplelol)")
        } catch (e: Exception) {
            status.text = "Could not load the built-in template: ${e.message}"
        }
    }

    private fun setTemplate(bytes: ByteArray, label: String) {
        val t = Template.parse(bytes, cacheDir)
        template = t
        templateLabel = label
        previewImgs = t.previewIcons().map { AndroidCodec.decode(it) }
        templateText.text = "$label · ${t.iconCount} icons · original colors ${rgbToHex(t.srcTile)} / ${rgbToHex(t.srcGlyph)}"
        refresh()
    }

    // ---------------------------------------------------------- picking files --
    private fun pick(mime: String, code: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        startActivityForResult(i, code)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw MtzException("Could not open that file")
            if (requestCode == reqTemplate) {
                setTemplate(bytes, uri.lastPathSegment?.substringAfterLast('/') ?: "custom template")
            } else if (requestCode == reqPicture) {
                setPicture(bytes, uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "")
            }
        } catch (e: MtzException) {
            toast(e.message ?: "Error")
        } catch (e: Exception) {
            toast("Something went wrong: ${e.message}")
        }
    }

    private fun setPicture(bytes: ByteArray, name: String) {
        val small = decodeOriented(bytes, 400, 400)
        thumb.setImageBitmap(small)
        val scale = 200f / max(small.width, small.height)
        val sm = if (scale < 1f) Bitmap.createScaledBitmap(small, (small.width * scale).toInt().coerceAtLeast(1), (small.height * scale).toInt().coerceAtLeast(1), true) else small
        val px = IntArray(sm.width * sm.height)
        sm.getPixels(px, 0, sm.width, 0, 0, sm.width, sm.height)
        palette = extractPalette(px).map { it.first }
        chosen = palette.firstOrNull()
        pictureBytes = bytes
        pictureName = name
        if (!nameTouched && name.isNotBlank()) {
            syncing = true
            nameInput.setText(name)
            syncing = false
            if (!fileTouched) { syncing = true; fileInput.setText(name); syncing = false }
        }
        renderSwatches()
        refresh()
    }

    private fun useHex() {
        try {
            chosen = hexToRgb(hexInput.text.toString())
            renderSwatches()
            refresh()
        } catch (e: MtzException) {
            toast(e.message ?: "Bad color")
        }
    }

    private fun renderSwatches() {
        swatches.removeAllViews()
        val all = palette.toMutableList()
        chosen?.let { if (it !in all) all.add(it) }
        for (c in all) {
            val v = View(this)
            val d = GradientDrawable()
            d.setColor(c or 0xFF000000.toInt())
            d.cornerRadius = dp(8).toFloat()
            d.setStroke(dp(if (c == chosen) 3 else 1), if (c == chosen) Color.BLACK else Color.GRAY)
            v.background = d
            v.setOnClickListener { chosen = c; renderSwatches(); refresh() }
            val p = LinearLayout.LayoutParams(dp(48), dp(48))
            p.rightMargin = dp(8)
            swatches.addView(v, p)
        }
    }

    // ------------------------------------------------------------- preview --
    private fun currentPair(): Pair<Int, Int>? {
        val c = chosen ?: return null
        val invert = styleGroup.checkedRadioButtonId != styleGroup.getChildAt(0).id
        return derivePalette(c, 0.10f + brightness.progress / 100f, invert)
    }

    private fun refresh() {
        val t = template ?: return
        val (tile, glyph) = currentPair() ?: return
        val n = previewImgs.size
        val cell = 72
        val strip = Bitmap.createBitmap(cell * n + 8, 80, Bitmap.Config.ARGB_8888)
        val cv = Canvas(strip)
        cv.drawColor(0xFF262626.toInt())
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for ((i, img) in previewImgs.withIndex()) {
            val bmp = Bitmap.createBitmap(recolorPixels(img.px, t.srcTile, t.srcGlyph, tile, glyph), img.w, img.h, Bitmap.Config.ARGB_8888)
            val x = 8 + i * cell
            cv.drawBitmap(bmp, null, Rect(x, 8, x + 64, 72), paint)
        }
        preview.setImageBitmap(strip)
        colorInfo.text = "tile ${rgbToHex(tile)}   glyph ${rgbToHex(glyph)}"
    }

    // ------------------------------------------------------------ image I/O --
    /** Decodes [bytes] with EXIF rotation applied, at least reqW x reqH (or smaller if the source is). */
    private fun decodeOriented(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) throw MtzException("That picture could not be read")
        val lo = min(reqW, reqH)
        val hi = max(reqW, reqH)
        var sample = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= lo &&
            max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= hi) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw MtzException("That picture could not be read")
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** Center-crops the picture to the template's wallpaper size and returns JPEG bytes. */
    private fun makeWallpaper(bytes: ByteArray, t: Template): ByteArray {
        var tw = 1080
        var th = 2340
        t.file(WALLPAPER_HOME)?.let { w ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(w, 0, w.size, o)
            if (o.outWidth > 0 && o.outHeight > 0) { tw = o.outWidth; th = o.outHeight }
        }
        val src = decodeOriented(bytes, tw, th)
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.BLACK)
        val scale = max(tw.toFloat() / src.width, th.toFloat() / src.height)
        val m = Matrix()
        m.postScale(scale, scale)
        m.postTranslate((tw - src.width * scale) / 2f, (th - src.height * scale) / 2f)
        cv.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        val bo = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 95, bo)
        return bo.toByteArray()
    }

    // ------------------------------------------------------------ generate --
    private fun generate() {
        val t = template
        val pair = currentPair()
        if (t == null) { toast("No template loaded"); return }
        if (pair == null) { toast("Choose a picture (or type a custom color) first"); return }
        val wantWall = wallCheck.isChecked
        val pic = pictureBytes
        if (wantWall && pic == null) { toast("Wallpaper is switched on but no picture is chosen"); return }
        val fileName = safeFilename(fileInput.text.toString())
        val themeName = nameInput.text.toString()
        val lock = lockCheck.isChecked

        generateBtn.isEnabled = false
        status.text = "Working…"
        Thread {
            try {
                val wp = if (wantWall && pic != null) makeWallpaper(pic, t) else null
                val bo = ByteArrayOutputStream()
                val res = buildMtz(t, bo, pair.first, pair.second, themeName, wp, true, lock, AndroidCodec)
                val uri = saveToDownloads(fileName, bo.toByteArray())
                runOnUiThread {
                    lastSaved = uri
                    shareBtn.isEnabled = true
                    generateBtn.isEnabled = true
                    status.text = "Saved to Downloads/$fileName\n${res.icons} icons recolored" +
                        (if (res.wallpaper) ", wallpaper included." else ".")
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    generateBtn.isEnabled = true
                    status.text = "Error: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }.start()
    }

    private fun saveToDownloads(name: String, data: ByteArray): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw MtzException("Could not create the file in Downloads")
        contentResolver.openOutputStream(uri)?.use { it.write(data) }
            ?: throw MtzException("Could not write the file")
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }

    private fun share() {
        val uri = lastSaved ?: return
        val i = Intent(Intent.ACTION_SEND)
        i.type = "application/octet-stream"
        i.putExtra(Intent.EXTRA_STREAM, uri)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Open or share MTZ"))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
