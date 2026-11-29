package com.hdenhancer.app

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.Effects
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@UnstableApi
class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var preview: ImageView
    private lateinit var shareBtn: Button
    private lateinit var photoScale: Spinner
    private lateinit var photoFormat: Spinner
    private lateinit var sharp: SeekBar
    private lateinit var colorFix: Switch
    private lateinit var videoRes: Spinner
    private lateinit var videoQuality: Spinner
    private lateinit var hevc: Switch

    private var lastUri: Uri? = null
    private var busy = false
    private val main = Handler(Looper.getMainLooper())

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        if (it.isNotEmpty()) processPhotos(it)
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.GetContent()) {
        it?.let { u -> processVideo(u) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(24))
        }
        fun label(t: String, size: Float = 14f) = TextView(this).apply {
            text = t; textSize = size; setPadding(0, dp(12), 0, dp(4))
        }
        fun spinner(items: List<String>) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        }

        root.addView(label("HD Enhancer 2.0", 26f))

        // ----- FOTO -----
        root.addView(label("FOTO", 18f))
        root.addView(label("Pembesaran"))
        photoScale = spinner(listOf("2x", "3x", "4x")); root.addView(photoScale)
        root.addView(label("Ketajaman"))
        sharp = SeekBar(this).apply { max = 100; progress = 50 }; root.addView(sharp)
        colorFix = Switch(this).apply { text = "Perbaiki warna otomatis"; isChecked = true }; root.addView(colorFix)
        root.addView(label("Format hasil"))
        photoFormat = spinner(listOf("JPG", "PNG")); root.addView(photoFormat)
        root.addView(Button(this).apply {
            text = "Pilih Foto (bisa banyak)"
            setOnClickListener { if (!busy) pickPhotos.launch("image/*") }
        })

        // ----- VIDEO -----
        root.addView(label("VIDEO", 18f))
        root.addView(label("Resolusi tujuan"))
        videoRes = spinner(listOf("720p", "1080p (Full HD)", "1440p (2K)", "2160p (4K)"))
        videoRes.setSelection(1); root.addView(videoRes)
        root.addView(label("Kualitas"))
        videoQuality = spinner(listOf("Standar", "Tinggi", "Maksimal"))
        videoQuality.setSelection(1); root.addView(videoQuality)
        hevc = Switch(this).apply { text = "H.265 (file lebih kecil)" }; root.addView(hevc)
        root.addView(Button(this).apply {
            text = "Pilih Video"
            setOnClickListener { if (!busy) pickVideo.launch("video/*") }
        })

        // ----- STATUS -----
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        status = label("Pilih foto atau video."); root.addView(status)
        preview = ImageView(this).apply { adjustViewBounds = true }
        root.addView(preview, LinearLayout.LayoutParams(-1, -2))
        shareBtn = Button(this).apply {
            text = "Bagikan hasil"; visibility = View.GONE
            setOnClickListener { shareLast() }
        }
        root.addView(shareBtn)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun say(t: String) { main.post { status.text = t } }
    private fun showBar(indeterminate: Boolean) {
        busy = true; bar.isIndeterminate = indeterminate; bar.progress = 0; bar.visibility = View.VISIBLE
    }
    private fun hideBar() { busy = false; bar.visibility = View.GONE }

    private fun shareLast() {
        val u = lastUri ?: return
        val mime = contentResolver.getType(u) ?: "*/*"
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, u)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Bagikan hasil"))
    }

    // ================= FOTO =================
    private fun processPhotos(uris: List<Uri>) {
        if (busy) return
        val scale = photoScale.selectedItemPosition + 2
        val amount = sharp.progress / 100f
        val fix = colorFix.isChecked
        val png = photoFormat.selectedItemPosition == 1
        showBar(true)
        thread {
            var ok = 0
            uris.forEachIndexed { i, uri ->
                say("Memproses foto ${i + 1} dari ${uris.size}…")
                try {
                    enhancePhoto(uri, scale, amount, fix, png)
                    ok++
                } catch (e: Throwable) {
                    say("Foto ${i + 1} gagal: ${e.message}")
                    Thread.sleep(1500)
                }
            }
            say("Selesai ✔ $ok dari ${uris.size} foto tersimpan di Pictures/HD")
            main.post { hideBar() }
        }
    }

    private fun enhancePhoto(uri: Uri, scale: Int, amount: Float, fix: Boolean, png: Boolean) {
        val src = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalStateException("foto tidak bisa dibaca")
        val s = min(scale.toDouble(), sqrt(24_000_000.0 / (src.width.toDouble() * src.height)))
        val factor = if (s < 1.05) 1.0 else s
        val tw = (src.width * factor).toInt()
        val th = (src.height * factor).toInt()
        var cur = src
        if (factor > 1.0) {
            while (cur.width * 2 < tw) {
                cur = Bitmap.createScaledBitmap(cur, cur.width * 2, cur.height * 2, true)
            }
            cur = Bitmap.createScaledBitmap(cur, tw, th, true)
        }
        if (fix) cur = fixColor(cur)
        val out = if (amount > 0f) sharpen(cur, amount) else cur
        lastUri = saveImage(out, png)

        val pv = 1024f / max(out.width, out.height)
        val small = if (pv < 1f)
            Bitmap.createScaledBitmap(out, (out.width * pv).toInt(), (out.height * pv).toInt(), true)
        else out
        main.post { preview.setImageBitmap(small); shareBtn.visibility = View.VISIBLE }
    }

    private fun fixColor(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val cm = ColorMatrix()
        cm.setSaturation(1.15f)
        val c = 1.08f
        val t = (-0.5f * c + 0.5f) * 255f
        cm.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f
        )))
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        p.colorFilter = ColorMatrixColorFilter(cm)
        Canvas(out).drawBitmap(src, 0f, 0f, p)
        return out
    }

    // sharpen 3x3 per baris (hemat memori)
    private fun sharpen(src: Bitmap, amount: Float): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val up = IntArray(w); val mid = IntArray(w); val dn = IntArray(w); val row = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(up, 0, w, 0, max(y - 1, 0), w, 1)
            src.getPixels(mid, 0, w, 0, y, w, 1)
            src.getPixels(dn, 0, w, 0, min(y + 1, h - 1), w, 1)
            for (x in 0 until w) {
                val l = max(x - 1, 0)
                val r = min(x + 1, w - 1)
                var px = 0xFF shl 24
                for (s in 16 downTo 0 step 8) {
                    val c = (mid[x] shr s) and 0xFF
                    val v = 5 * c - ((up[x] shr s) and 0xFF) - ((dn[x] shr s) and 0xFF) -
                            ((mid[l] shr s) and 0xFF) - ((mid[r] shr s) and 0xFF)
                    val res = (c + amount * (v - c)).toInt().coerceIn(0, 255)
                    px = px or (res shl s)
                }
                row[x] = px
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        return out
    }

    private fun saveImage(bmp: Bitmap, png: Boolean): Uri {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "HD_${System.currentTimeMillis()}." + (if (png) "png" else "jpg"))
            put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/HD")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
        contentResolver.openOutputStream(uri)!!.use {
            bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 98, it)
        }
        return uri
    }

    // ================= VIDEO =================
    private fun processVideo(uri: Uri) {
        if (busy) return
        val pos = videoRes.selectedItemPosition
        val target = intArrayOf(720, 1080, 1440, 2160)[pos]
        val base = intArrayOf(8_000_000, 16_000_000, 30_000_000, 50_000_000)[pos]
        val mult = floatArrayOf(0.6f, 1.0f, 1.6f)[videoQuality.selectedItemPosition]
        val bitrate = (base * mult).toInt()

        var info = "Memproses video…"
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(this, uri)
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            val height = if (rot == 90 || rot == 270) w else h
            if (height > 0) info = "Video asli ${height}p → ${target}p…"
        } catch (e: Exception) {
        } finally {
            mmr.release()
        }
        say(info)

        val outFile = File(cacheDir, "hd_${System.currentTimeMillis()}.mp4")
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(listOf(), listOf(Presentation.createForHeight(target))))
            .build()
        val encoder = DefaultEncoderFactory.Builder(this)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .build()
        val transformer = Transformer.Builder(this)
            .setVideoMimeType(if (hevc.isChecked) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setEncoderFactory(encoder)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    bar.progress = 100
                    thread {
                        try {
                            val thumb = try {
                                val r = MediaMetadataRetriever()
                                r.setDataSource(outFile.absolutePath)
                                val f = r.getFrameAtTime(0)
                                r.release()
                                f
                            } catch (e: Exception) { null }
                            lastUri = saveVideo(outFile)
                            say("Selesai ✔ Tersimpan di Movies/HD")
                            main.post {
                                if (thumb != null) preview.setImageBitmap(thumb)
                                shareBtn.visibility = View.VISIBLE
                            }
                        } catch (e: Throwable) {
                            say("Gagal menyimpan: ${e.message}")
                        } finally {
                            outFile.delete()
                            main.post { hideBar() }
                        }
                    }
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    say("Gagal: ${exportException.message}")
                    hideBar()
                }
            })
            .build()

        showBar(false)
        transformer.start(edited, outFile.absolutePath)
        val holder = ProgressHolder()
        val poll = object : Runnable {
            override fun run() {
                if (!busy) return
                if (transformer.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    bar.progress = holder.progress
                }
                main.postDelayed(this, 500)
            }
        }
        main.postDelayed(poll, 500)
    }

    private fun saveVideo(file: File): Uri {
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "HD_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/HD")
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)!!
        contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        return uri
    }
}
