package com.entropic.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

sealed class BackdropSelection {
    object ThemeSurface : BackdropSelection()
    object Transparent : BackdropSelection()
    data class SolidColor(val hex: String) : BackdropSelection()
    data class Gradient(val startHex: String, val endHex: String) : BackdropSelection()
    data class ImageFile(val fileName: String) : BackdropSelection()
}

data class WallhavenItem(
    val id: String,
    val thumbUrl: String,
    val fullUrl: String,
    val resolution: String
)

data class GradientPreset(
    val name: String,
    val startHex: String,
    val endHex: String
)

object BackdropPresets {
    val gradients: List<GradientPreset> = listOf(
        GradientPreset("Obsidian Cyan", "#0E1C2A", "#102C3D"),
        GradientPreset("Steam Deep", "#111E2E", "#1E3A5F"),
        GradientPreset("Debian Crimson", "#2E0E18", "#6B1B30"),
        GradientPreset("Ubuntu Aubergine", "#2D0F24", "#5E2142"),
        GradientPreset("Arch Cobalt", "#0D2238", "#17517E"),
        GradientPreset("Nord Aurora", "#26303F", "#384E64"),
        GradientPreset("Emerald Slate", "#0E2923", "#1A5243"),
        GradientPreset("Sunset Ember", "#2F1912", "#6E351B"),
        GradientPreset("Midnight Violet", "#181533", "#362B66"),
        GradientPreset("Graphite Steel", "#171C23", "#2A323D"),
        GradientPreset("Warm Sand", "#DDD4C3", "#C5B9A3"),
        GradientPreset("Arctic Mist", "#DCE4EC", "#C2CFD9")
    )

    val solids: List<Pair<String, String>> = listOf(
        "Metro Cobalt" to "#15437A",
        "Metro Teal" to "#0E5A5C",
        "Metro Emerald" to "#155734",
        "Metro Crimson" to "#7A1C2B",
        "Metro Amber" to "#8A510A",
        "Metro Indigo" to "#32266B",
        "Charcoal" to "#1C222B",
        "Warm Paper" to "#EFECE3"
    )
}

/**
 * Deterministic vector preview view that bypasses ImageView intrinsic-size quirks
 * and supports horizontal mirroring for axis-aware Search Capsule icons.
 */
class SvgCanvasView(
    context: Context,
    private var parsedSvg: ParsedSvg? = null,
    private var tintColor: Int? = null,
    private var mirrorHorizontal: Boolean = false
) : View(context) {

    private var drawable: MiniSvgDrawable? = parsedSvg?.let { MiniSvgDrawable(it, tintColor, mirrorHorizontal) }
    // Reused per-draw bounds (round-7 L-1): every icon-grid invalidate reallocates here.
    private val drawableBounds = Rect()

    fun setSvg(svg: ParsedSvg?, tint: Int?, mirror: Boolean = mirrorHorizontal) {
        parsedSvg = svg
        tintColor = tint
        mirrorHorizontal = mirror
        drawable = svg?.let { MiniSvgDrawable(it, tint, mirror) }
        invalidate()
    }

    fun setMirrored(mirror: Boolean) {
        if (mirrorHorizontal == mirror) return
        mirrorHorizontal = mirror
        drawable?.mirrorHorizontal = mirror
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = drawable ?: return
        drawableBounds.set(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom)
        d.bounds = drawableBounds
        d.draw(canvas)
    }
}

object AssetRepository {
    private val ioPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "entropic-asset-io").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val svgMemCache = LruCache<String, ParsedSvg>(180)
    private val bitmapMemCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    // Round-16 F2: canonical decode-target width for a FULL backdrop bitmap — the
    // width imports and Wallhaven downloads decode at and the width getCachedBitmap
    // serves. Every backdrop entry is keyed "$fileName|$decodeWidth" (the r12 M-4
    // width-partitioned cache); the import/download write sites used the BARE
    // fileName, which no loadBackdropBitmap read could ever hit — the same bitmap
    // landed under two keys and post-restart reads missed it.
    private const val FULL_BACKDROP_WIDTH_PX = 1920

    private fun backdropCacheKey(fileName: String, decodeWidthPx: Int): String =
        "$fileName|$decodeWidthPx"

    private fun iconsDir(context: Context): File =
        File(context.filesDir, "icons").apply { if (!exists()) mkdirs() }

    private fun backdropsDir(context: Context): File =
        File(context.filesDir, "backdrops").apply { if (!exists()) mkdirs() }

    private fun iconFileName(iconKey: String): String =
        iconKey.replace(":", "__").replace("/", "_").replace("\\", "_").replace("..", "_") + ".svg"

    fun getCachedSvg(context: Context, iconKey: String): ParsedSvg? {
        // r11 L-6: memory-cache-only on purpose. This used to read the icon file and
        // run the full tag/attr regex parse on the CALLER's thread (main, for tile
        // binds) after every eviction from the count-bounded memory cache — cold-start
        // jank for a grid of icons, tens of ms per bind for large ones. Misses now go
        // through loadIconSvg's ioPool path (file read + parse + post back); every
        // synchronous caller already had that async fallback wired.
        if (iconKey.isBlank()) return null
        return svgMemCache.get(iconKey)
    }

    // Keys whose downloaded SVG fails to parse: without negative caching, every bind
    // retried the network round-trip forever (fetch → write → parse-fail → self-heal
    // delete → refetch...). Bounded so a transient parse failure doesn't poison a key
    // for the process lifetime.
    private val unparseableIconKeys = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )

    fun loadIconSvg(context: Context, iconKey: String, onLoaded: (ParsedSvg?) -> Unit) {
        if (iconKey.isBlank()) {
            onLoaded(null)
            return
        }
        if (iconKey in unparseableIconKeys) {
            onLoaded(null)
            return
        }
        getCachedSvg(context, iconKey)?.let {
            onLoaded(it)
            return
        }
        val appCtx = context.applicationContext
        ioPool.execute {
            val file = File(iconsDir(appCtx), iconFileName(iconKey))
            var svgXml: String? = if (file.exists()) runCatching { file.readText() }.getOrNull() else null
            var parsed: ParsedSvg? = null
            if (!svgXml.isNullOrBlank()) {
                parsed = MiniSvgParser.parse(svgXml)
                if (parsed == null) {
                    // Self-heal: a truncated/corrupt cache entry (e.g. the process died
                    // mid-write) must not poison this icon forever — evict and refetch.
                    runCatching { file.delete() }
                    svgXml = null
                }
            }
            if (svgXml.isNullOrBlank()) {
                val parts = iconKey.split(":")
                if (parts.size == 2) {
                    val encPrefix = java.net.URLEncoder.encode(parts[0], "UTF-8").replace("+", "%20")
                    val encName = java.net.URLEncoder.encode(parts[1], "UTF-8").replace("+", "%20")
                    val url = "https://api.iconify.design/$encPrefix/$encName.svg"
                    svgXml = httpGetString(url)
                    if (!svgXml.isNullOrBlank() && svgXml.contains("<svg")) {
                        parsed = MiniSvgParser.parse(svgXml)
                        if (parsed != null) {
                            // Persist only PARSEABLE downloads: writing first and parsing
                            // later left unparseable files that the self-heal deletes, so
                            // every bind refetched them.
                            writeTextAtomically(file, svgXml)
                        } else {
                            unparseableIconKeys.add(iconKey)
                            if (unparseableIconKeys.size > 64) {
                                // Crude bound: drop the set and let live keys retry.
                                unparseableIconKeys.clear()
                            }
                        }
                    } else {
                        // r11 L-5: a failed fetch (offline, DNS, 404) or a 200 body with
                        // no <svg (captive-portal intercept, proxy error page) is
                        // negative-cached too — without this, every later bind of the
                        // key repeated the full network round trip (9s connect / 12s
                        // read timeouts) on ioPool for the process lifetime. The 64-entry
                        // bound self-heals transient failures once churn clears the set.
                        unparseableIconKeys.add(iconKey)
                        if (unparseableIconKeys.size > 64) {
                            unparseableIconKeys.clear()
                        }
                    }
                }
            }
            if (parsed != null) svgMemCache.put(iconKey, parsed)
            mainHandler.post { onLoaded(parsed) }
        }
    }

    fun saveIconSvgToCache(context: Context, iconKey: String, svgXml: String, parsed: ParsedSvg) {
        // Round-20 M-7: a successful parse + persist of this exact key is proof
        // the icon is parseable — un-poison the negative cache. Without this, a
        // key that failed ONE fetch at a moment its disk file was absent stayed
        // blank for the process lifetime: loadIconSvg short-circuits on the set
        // BEFORE its own cache lookup, so even after the browser re-fetched the
        // icon (this save) and it rendered from the mem cache, the next
        // eviction-triggered rebind hit the still-poisoned set and the icon
        // went permanently blank until process restart.
        unparseableIconKeys.remove(iconKey)
        svgMemCache.put(iconKey, parsed)
        val appCtx = context.applicationContext
        ioPool.execute {
            runCatching { writeTextAtomically(File(iconsDir(appCtx), iconFileName(iconKey)), svgXml) }
        }
    }

    /**
     * tmp-file + rename write (same contract as EntropicStore.atomicWrite) so a process
     * kill mid-save can never leave a truncated cache file behind.
     */
    private fun writeTextAtomically(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.${Thread.currentThread().id}.tmp")
        runCatching {
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                try {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    )
                }
            }
        }.onFailure {
            tmp.delete()
        }
    }

    fun getCachedBitmap(fileName: String): Bitmap? {
        if (fileName.isBlank()) return null
        // Round-16 F2: reads the FULL-width entry — the one import/download now write
        // and loadBackdropBitmap(FULL_BACKDROP_WIDTH_PX) re-creates after a restart.
        // Width-specific consumers (the backdrop browser's previews) keep going through
        // loadBackdropBitmap with their own decode width.
        return bitmapMemCache.get(backdropCacheKey(fileName, FULL_BACKDROP_WIDTH_PX))
    }

    fun loadBackdropBitmap(
        context: Context,
        fileName: String,
        maxWidthPx: Int = FULL_BACKDROP_WIDTH_PX,
        onLoaded: (Bitmap?) -> Unit
    ) {
        if (fileName.isBlank()) {
            onLoaded(null)
            return
        }
        // r12 M-4: the decode width is part of the key — the backdrop browser's 480px
        // previews used to be stored under the bare fileName, so the hero renderer's
        // full-width load cache-hit the thumbnail and drew the wallpaper upscaled ~3x.
        val cacheKey = backdropCacheKey(fileName, maxWidthPx)
        bitmapMemCache.get(cacheKey)?.let {
            onLoaded(it)
            return
        }
        val appCtx = context.applicationContext
        ioPool.execute {
            val dir = backdropsDir(appCtx)
            val file = File(dir, fileName)
            val insideDir = runCatching {
                file.canonicalPath.startsWith(dir.canonicalPath + File.separator)
            }.getOrDefault(false)
            val bmp = if (insideDir && file.exists()) decodeSampledFile(file, maxWidthPx) else null
            if (bmp != null) bitmapMemCache.put(cacheKey, bmp)
            mainHandler.post { onLoaded(bmp) }
        }
    }

    fun listSavedBackdrops(context: Context): List<File> =
        backdropsDir(context).listFiles()
            // Round-13 L-2: interrupted-write artifacts (*.tmp from the tmp+rename
            // paths) must never surface as selectable backdrops — a kill mid-compress
            // leaves a non-empty truncated file the Local Files tab would offer.
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun importLocalImage(context: Context, uri: Uri, onDone: (String?) -> Unit) {
        val appCtx = context.applicationContext
        ioPool.execute {
            val storedName = runCatching {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                appCtx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, boundsOpts)
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = calculateSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, FULL_BACKDROP_WIDTH_PX)
                }
                val rawBmp = appCtx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)
                } ?: return@runCatching null

                val orientation = runCatching {
                    appCtx.contentResolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

                val bmp = applyExifOrientation(rawBmp, orientation)

                val fileName = "local_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg"
                val outFile = File(backdropsDir(appCtx), fileName)
                // Round-13 M-10 / Round-14 M-5+L-1+L-2: tmp + rename AND the compress
                // RESULT is checked — compress returns false (never throws) when the
                // native encoder's stream write fails (classic: storage filling during a
                // multi-MB 1920px compress), and an unchecked false renamed a truncated
                // file into place as success: listed forever by listSavedBackdrops
                // (length>0, not .tmp), undecodable, un-removable by the wh_-only sweep.
                val tmp = File(outFile.parentFile, "${outFile.name}.${System.nanoTime()}.${Thread.currentThread().id}.tmp")
                var wroteOk = false
                try {
                    FileOutputStream(tmp).use { fos -> wroteOk = bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos) }
                } catch (e: Exception) {
                    tmp.delete()
                    bmp.recycle()
                    throw e
                }
                if (wroteOk && tmp.renameTo(outFile)) {
                    // Round-16 F2: the full-width entry — the key loadBackdropBitmap
                    // reads and getCachedBitmap serves (the bare fileName was written
                    // here before, unreachable by either reader of the same bitmap).
                    bitmapMemCache.put(backdropCacheKey(fileName, FULL_BACKDROP_WIDTH_PX), bmp)
                    fileName
                } else {
                    // Rename failure gets ONE guarded fallback write (itself checked);
                    // a compress failure or a double failure reports null instead of
                    // stranding a truncated file as a success the session masks via
                    // bitmapMemCache until restart.
                    tmp.delete()
                    var fallbackOk = false
                    runCatching {
                        FileOutputStream(outFile).use { fos ->
                            fallbackOk = bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                        }
                    }
                    if (fallbackOk) {
                        bitmapMemCache.put(backdropCacheKey(fileName, FULL_BACKDROP_WIDTH_PX), bmp)
                        fileName
                    } else {
                        outFile.delete()
                        bmp.recycle()
                        null
                    }
                }
            }.getOrNull()
            mainHandler.post { onDone(storedName) }
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    fun searchIconify(
        query: String,
        limit: Int = 36,
        onResult: (Result<List<String>>) -> Unit
    ) {
        ioPool.execute {
            val res = runCatching {
                val enc = URLEncoder.encode(query.trim().ifBlank { "linux" }, "UTF-8")
                val raw = httpGetString("https://api.iconify.design/search?query=$enc&limit=$limit")
                    ?: error("Network unreachable")
                val json = JSONObject(raw)
                val arr = json.optJSONArray("icons") ?: return@runCatching emptyList<String>()
                buildList {
                    for (i in 0 until arr.length()) {
                        val key = arr.optString(i, "")
                        if (key.split(":").let { it.size == 2 && it[0].isNotBlank() && it[1].isNotBlank() }) add(key)
                    }
                }
            }
            mainHandler.post { onResult(res) }
        }
    }

    fun fetchIconifyBatch(
        iconKeys: List<String>,
        onBatchChunk: (Map<String, Pair<String, ParsedSvg>>) -> Unit
    ) {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        iconKeys.forEach { key ->
            val parts = key.split(":")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                grouped.getOrPut(parts[0]) { mutableListOf() }.add(parts[1])
            }
        }
        if (grouped.isEmpty()) {
            mainHandler.post { onBatchChunk(emptyMap()) }
            return
        }
        grouped.forEach { (prefix, names) ->
            ioPool.execute {
                val chunk = HashMap<String, Pair<String, ParsedSvg>>()
                val encPrefix = java.net.URLEncoder.encode(prefix, "UTF-8").replace("+", "%20")
                val joined = names.joinToString(",") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                val raw = httpGetString("https://api.iconify.design/$encPrefix.json?icons=$joined")
                if (!raw.isNullOrBlank()) {
                    runCatching {
                        val root = JSONObject(raw)
                        val defaultW = root.optDouble("width", 24.0).toFloat()
                        val defaultH = root.optDouble("height", 24.0).toFloat()
                        val iconsObj = root.optJSONObject("icons") ?: return@runCatching
                        val aliasesObj = root.optJSONObject("aliases")
                        names.forEach { name ->
                            val aliasObj = aliasesObj?.optJSONObject(name)
                            val iconObj = iconsObj.optJSONObject(name)
                                ?: aliasObj?.optString("parent", "")?.takeIf { it.isNotBlank() }?.let { iconsObj.optJSONObject(it) }
                                ?: return@forEach
                            val body = iconObj.optString("body", "")
                            if (body.isBlank()) return@forEach
                            val left = (if (aliasObj?.has("left") == true) aliasObj.optDouble("left", 0.0) else iconObj.optDouble("left", 0.0)).toFloat()
                            val top = (if (aliasObj?.has("top") == true) aliasObj.optDouble("top", 0.0) else iconObj.optDouble("top", 0.0)).toFloat()
                            val w = (if (aliasObj?.has("width") == true) aliasObj.optDouble("width", defaultW.toDouble()) else iconObj.optDouble("width", defaultW.toDouble())).toFloat()
                            val h = (if (aliasObj?.has("height") == true) aliasObj.optDouble("height", defaultH.toDouble()) else iconObj.optDouble("height", defaultH.toDouble())).toFloat()
                            val hFlip = (aliasObj?.optBoolean("hFlip", false) == true) xor (iconObj.optBoolean("hFlip", false))
                            val vFlip = (aliasObj?.optBoolean("vFlip", false) == true) xor (iconObj.optBoolean("vFlip", false))
                            val rotate = ((aliasObj?.optInt("rotate", 0) ?: 0) + iconObj.optInt("rotate", 0)) and 3
                            val transformParts = ArrayList<String>(3)
                            if (rotate != 0) {
                                transformParts.add("rotate(${rotate * 90} ${left + w / 2f} ${top + h / 2f})")
                            }
                            if (hFlip || vFlip) {
                                val sx = if (hFlip) -1f else 1f
                                val sy = if (vFlip) -1f else 1f
                                val tx = if (hFlip) (2f * left + w) else 0f
                                val ty = if (vFlip) (2f * top + h) else 0f
                                transformParts.add("translate($tx $ty) scale($sx $sy)")
                            }
                            val wrappedBody = if (transformParts.isNotEmpty()) {
                                """<g transform="${transformParts.joinToString(" ")}">$body</g>"""
                            } else body
                            val oddRotate = (rotate and 1) == 1
                            val vbX = if (oddRotate) left + (w - h) * 0.5f else left
                            val vbY = if (oddRotate) top + (h - w) * 0.5f else top
                            val vbW = if (oddRotate) h else w
                            val vbH = if (oddRotate) w else h
                            val xml = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="$vbX $vbY $vbW $vbH">$wrappedBody</svg>"""
                            val parsed = MiniSvgParser.parse(xml)
                            if (parsed != null) {
                                chunk["$prefix:$name"] = xml to parsed
                            }
                        }
                    }
                }
                // Always deliver a chunk (empty on network/parse failure): callers hold
                // per-key in-flight tokens that are only released inside the callback,
                // so swallowing the failure would permanently disable future lookups
                // for those keys.
                mainHandler.post { onBatchChunk(chunk) }
            }
        }
    }

    fun searchWallhaven(query: String, onResult: (Result<List<WallhavenItem>>) -> Unit) {
        ioPool.execute {
            val res = runCatching {
                val trimmed = query.trim()
                val url = if (trimmed.isEmpty()) {
                    "https://wallhaven.cc/api/v1/search?purity=100&atleast=1280x720&ratios=16x9,16x10&sorting=toplist&topRange=1M"
                } else {
                    val enc = URLEncoder.encode(trimmed, "UTF-8")
                    "https://wallhaven.cc/api/v1/search?q=$enc&purity=100&atleast=1280x720&ratios=16x9,16x10&sorting=relevance"
                }
                val raw = httpGetString(url) ?: error("Wallhaven unreachable")
                val json = JSONObject(raw)
                val data = json.optJSONArray("data") ?: return@runCatching emptyList<WallhavenItem>()
                buildList {
                    for (i in 0 until data.length()) {
                        val item = data.optJSONObject(i) ?: continue
                        val id = item.optString("id", "")
                        val path = item.optString("path", "")
                        val thumbs = item.optJSONObject("thumbs")
                        val thumb = thumbs?.optString("large", "")
                            ?.ifBlank { thumbs.optString("small", "") } ?: ""
                        val resLabel = item.optString("resolution", "")
                        if (id.isNotBlank() && path.isNotBlank() && thumb.isNotBlank()) {
                            add(WallhavenItem(id, thumb, path, resLabel))
                        }
                    }
                }
            }
            mainHandler.post { onResult(res) }
        }
    }

    fun fetchThumbnailBitmap(url: String, onLoaded: (Bitmap?) -> Unit) {
        bitmapMemCache.get(url)?.let {
            onLoaded(it)
            return
        }
        ioPool.execute {
            val bmp = httpGetBitmap(url, maxWidthPx = 480)
            if (bmp != null) bitmapMemCache.put(url, bmp)
            mainHandler.post { onLoaded(bmp) }
        }
    }

    fun downloadWallhavenBackdrop(context: Context, item: WallhavenItem, onDone: (String?) -> Unit) {
        val safeId = item.id.replace(Regex("[^A-Za-z0-9_-]"), "")
        if (safeId.isBlank()) {
            onDone(null)
            return
        }
        val fileName = "wh_${safeId}.jpg"
        val appCtx = context.applicationContext
        ioPool.execute {
            val saved = runCatching {
                val dir = backdropsDir(appCtx)
                val destFile = File(dir, fileName)
                val validPath = runCatching {
                    destFile.canonicalPath.startsWith(dir.canonicalPath + File.separator)
                }.getOrDefault(false)
                if (!validPath) return@runCatching null
                if (destFile.exists() && destFile.length() > 0L) {
                    return@runCatching fileName
                }
                val bmp = httpGetBitmap(item.fullUrl, maxWidthPx = FULL_BACKDROP_WIDTH_PX) ?: return@runCatching null
                val tmp = File(destFile.parentFile, "${destFile.name}.${System.nanoTime()}.${Thread.currentThread().id}.tmp")
                var wroteOk = false
                try {
                    FileOutputStream(tmp).use { fos -> wroteOk = bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos) }
                } catch (e: Exception) {
                    tmp.delete()
                    bmp.recycle()
                    throw e
                }
                if (wroteOk && tmp.renameTo(destFile)) {
                    // Round-16 F2: the full-width entry (see importLocalImage's twin).
                    bitmapMemCache.put(backdropCacheKey(fileName, FULL_BACKDROP_WIDTH_PX), bmp)
                    fileName
                } else {
                    tmp.delete()
                    var fallbackOk = false
                    runCatching {
                        FileOutputStream(destFile).use { fos ->
                            fallbackOk = bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                        }
                    }
                    if (fallbackOk) {
                        bitmapMemCache.put(backdropCacheKey(fileName, FULL_BACKDROP_WIDTH_PX), bmp)
                        fileName
                    } else {
                        destFile.delete()
                        bmp.recycle()
                        null
                    }
                }
            }.getOrNull()
            mainHandler.post { onDone(saved) }
        }
    }

    fun cacheSizeLabel(context: Context): String {
        val iconBytes = iconsDir(context).listFiles()?.sumOf { it.length() } ?: 0L
        val bgBytes = backdropsDir(context).listFiles()
            ?.filter { it.name.startsWith("wh_") }
            ?.sumOf { it.length() } ?: 0L
        val totalKb = (iconBytes + bgBytes) / 1024L
        return if (totalKb >= 1024L) String.format(java.util.Locale.ROOT, "%.1f MB", totalKb / 1024f) else "$totalKb KB"
    }

    fun cacheSizeLabelAsync(context: Context, onDone: (String) -> Unit) {
        val appCtx = context.applicationContext
        ioPool.execute {
            val label = runCatching { cacheSizeLabel(appCtx) }.getOrDefault("0 KB")
            mainHandler.post { onDone(label) }
        }
    }

    fun listSavedBackdropsAsync(context: Context, onDone: (List<File>) -> Unit) {
        val appCtx = context.applicationContext
        ioPool.execute {
            val files = runCatching { listSavedBackdrops(appCtx) }.getOrDefault(emptyList())
            mainHandler.post { onDone(files) }
        }
    }

    fun clearAllCaches(context: Context, onDone: (() -> Unit)? = null) {
        // Round-20 M-7: the user's explicit force-refetch action must clear the
        // negative cache too — it used to evict both caches and delete the
        // files, but loadIconSvg's unparseable-set check (which precedes its own
        // cache lookup) kept returning null for every previously-failed key, so
        // "Clear Cache" never repaired a blank icon until process restart.
        unparseableIconKeys.clear()
        svgMemCache.evictAll()
        bitmapMemCache.evictAll()
        VectorMaskHelper.clearCache()
        val appCtx = context.applicationContext
        ioPool.execute {
            unparseableIconKeys.clear()
            svgMemCache.evictAll()
            bitmapMemCache.evictAll()
            VectorMaskHelper.clearCache()
            iconsDir(appCtx).listFiles()?.forEach { runCatching { it.delete() } }
            val now = System.currentTimeMillis()
            backdropsDir(appCtx).listFiles()
                ?.filter {
                    it.name.startsWith("wh_") ||
                        (it.name.endsWith(".tmp") && now - it.lastModified() > 5 * 60_000L)
                }
                ?.forEach { runCatching { it.delete() } }
            if (onDone != null) {
                mainHandler.post { onDone() }
            }
        }
    }

    private fun httpGetString(urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 9000
            readTimeout = 12000
            setRequestProperty("User-Agent", "EntropicUI/1.0 (Android)")
            setRequestProperty("Accept", "application/json,image/svg+xml,*/*")
        }
        try {
            if (conn.responseCode in 200..299) {
                val maxBytes = 4 * 1024 * 1024
                conn.inputStream.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) return@runCatching null
                        out.write(buf, 0, n)
                    }
                    out.toString("UTF-8")
                }
            } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun httpGetBitmap(urlStr: String, maxWidthPx: Int): Bitmap? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 16000
            setRequestProperty("User-Agent", "EntropicUI/1.0 (Android)")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val maxBytes = 20 * 1024 * 1024
            val out = object : java.io.ByteArrayOutputStream() {
                fun rawBuf(): ByteArray = buf
                fun byteCount(): Int = count
            }
            conn.inputStream.use { stream ->
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = stream.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) return@runCatching null
                    out.write(chunk, 0, n)
                }
            }
            val raw = out.rawBuf()
            val len = out.byteCount()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, len, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxWidthPx)
            }
            BitmapFactory.decodeByteArray(raw, 0, len, opts)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun decodeSampledFile(file: File, maxWidthPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxWidthPx)
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    private fun calculateSampleSize(rawW: Int, rawH: Int, maxW: Int): Int {
        if (rawW <= 0 || rawH <= 0 || maxW <= 0) return 1
        var sample = 1
        // Sample against BOTH axes so decoded dimensions stay <= maxW and never
        // blow past the 24 MB bitmapMemCache limit (3800x2138 ARGB_8888 = 32.5 MB).
        while ((rawW / sample) > maxW || (rawH / sample) > maxW) {
            sample *= 2
        }
        return sample
    }
}

// ============================================================================
// KEYLESS ICONIFY VECTOR ICON BROWSER MODAL
// ============================================================================

object IconifyBrowserModal {
    private val quickQueries = listOf(
        "steam", "debian", "ubuntu", "arch", "linux", "brave", "edge", "terminal", "gamepad", "folder", "settings"
    )

    fun show(
        context: Context,
        theme: ThemeState,
        titleText: String = "Vector Icons",
        allowClear: Boolean = true,
        onSelected: (String) -> Unit,
        onClear: (() -> Unit)? = null
    ) {
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
        val searchGen = AtomicInteger(0)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(16)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(DatumTokens.plateColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), safeColor(theme.border))
            }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = titleText
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (allowClear && onClear != null) {
            header.addView(makeModalActionBtn(context, theme, "Use Default", accent = false) {
                dialog.dismiss()
                onClear()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(8) }
            })
        }
        val closeBtn = GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textPrimary), safeColor(theme.accent)),
            iconSizeDp = 16, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
        ).apply { setOnClickListener { dialog.dismiss() } }
        header.addView(closeBtn)
        root.addView(header)

        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        val searchInput = EditText(context).apply {
            hint = "Search Iconify (steam, debian, ubuntu, edge...)"
            textSize = 14f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(safeColor(theme.textPrimary))
            setHintTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            background = GradientDrawable().apply {
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), safeColor(theme.border))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val goBtn = makeModalActionBtn(context, theme, "Search", accent = true) {}
        searchRow.addView(searchInput)
        searchRow.addView(goBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = context.dp(8) })
        root.addView(searchRow)

        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        }
        root.addView(chipScroll)

        val statusTv = TextView(context).apply {
            text = "Loading icons..."
            textSize = 12f
            setTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(2), context.dp(8), 0, context.dp(6))
        }
        root.addView(statusTv)

        val gridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val resultsScroll = ScrollView(context).apply {
            addView(gridContainer)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(resultsScroll)

        val cellMap = HashMap<String, SvgCanvasView>()
        val cachedXmlMap = HashMap<String, Pair<String, ParsedSvg>>()
        // Round-7 L-8: a card tapped before its batch chunk landed dismisses the dialog
        // immediately — remember the pick so the chunk callback still persists the SVG
        // (the consumer would otherwise re-download from Iconify what we had in hand).
        var pendingIconPick: String? = null

        fun runSearch(query: String) {
            val gen = searchGen.incrementAndGet()
            statusTv.text = "Searching \"$query\"..."
            gridContainer.removeAllViews()
            cellMap.clear()
            cachedXmlMap.clear()
            pendingIconPick = null

            AssetRepository.searchIconify(query, limit = 36) { result ->
                if (gen != searchGen.get() || !dialog.isShowing) return@searchIconify
                result.onFailure {
                    statusTv.text = "Offline or Iconify unreachable. Check Wi-Fi and retry."
                }.onSuccess { icons ->
                    if (icons.isEmpty()) {
                        statusTv.text = "No vectors matched \"$query\"."
                        return@onSuccess
                    }
                    statusTv.text = "${icons.size} vectors — click any icon to apply"
                    val cols = 6
                    val gap = context.dp(8)
                    val tint = safeColor(theme.textPrimary)

                    icons.chunked(cols).forEach { rowIcons ->
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = gap }
                        }
                        for (i in 0 until cols) {
                            val key = rowIcons.getOrNull(i)
                            if (key == null) {
                                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                                    if (i > 0) marginStart = gap
                                })
                                continue
                            }
                            val card = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                gravity = Gravity.CENTER
                                isFocusable = true
                                setPadding(context.dp(8), context.dp(10), context.dp(8), context.dp(8))
                                val idleBg = GradientDrawable().apply {
                                    setColor(DatumTokens.wellColor(theme))
                                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                    setStroke(context.dp(1), safeColor(theme.border))
                                }
                                val hoverBg = GradientDrawable().apply {
                                    // Round-13 L-7: canonical signal-wash token (0x24 dark /
                                    // 0x1F light polarity) instead of a hardcoded alpha-32
                                    // duplicate — the same hover wash rendered at two
                                    // different intensities within this one modal.
                                    setColor(DatumTokens.signalWashColor(theme))
                                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                    setStroke(context.dp(1), safeColor(theme.accent))
                                }
                                background = idleBg
                                setOnHoverListener { _, e ->
                                    when (e.actionMasked) {
                                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                                        MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idleBg
                                    }
                                    false
                                }
                                setOnFocusChangeListener { _, hasFocus ->
                                    background = if (hasFocus) hoverBg else idleBg
                                }
                                setOnClickListener {
                                    val ready = cachedXmlMap[key]
                                    if (ready != null) {
                                        AssetRepository.saveIconSvgToCache(context, key, ready.first, ready.second)
                                    } else {
                                        pendingIconPick = key
                                    }
                                    dialog.dismiss()
                                    onSelected(key)
                                }
                            }
                            val svgView = SvgCanvasView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(context.dp(34), context.dp(34))
                            }
                            val shortName = key.substringAfter(":")
                            val nameTv = TextView(context).apply {
                                text = shortName
                                textSize = 10.5f
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                gravity = Gravity.CENTER
                                setTextColor(safeColor(theme.textMuted))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { topMargin = context.dp(6) }
                            }
                            card.addView(svgView)
                            card.addView(nameTv)
                            cellMap[key] = svgView
                            row.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (i > 0) marginStart = gap
                            })
                        }
                        gridContainer.addView(row)
                    }

                    AssetRepository.fetchIconifyBatch(icons) { chunk ->
                        // L-8: honor a pending early-card-click even though the dialog is
                        // already dismissing — the isShowing guard below would otherwise
                        // drop the user's pick and force the consumer to re-download the
                        // SVG it had in hand.
                        pendingIconPick?.let { pick ->
                            chunk[pick]?.let { pair ->
                                AssetRepository.saveIconSvgToCache(context, pick, pair.first, pair.second)
                            }
                            if (pick in chunk) pendingIconPick = null
                        }
                        if (gen != searchGen.get() || !dialog.isShowing) return@fetchIconifyBatch
                        chunk.forEach { (k, pair) ->
                            cachedXmlMap[k] = pair
                            cellMap[k]?.setSvg(pair.second, tint)
                        }
                    }
                }
            }
        }

        quickQueries.forEach { chip ->
            val chipBtn = makeModalActionBtn(context, theme, chip, accent = false) {
                searchInput.setText(chip)
                runSearch(chip)
            }
            chipRow.addView(chipBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(6) })
        }

        goBtn.setOnClickListener { runSearch(searchInput.text.toString().ifBlank { "linux" }) }
        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                runSearch(searchInput.text.toString().ifBlank { "linux" })
                true
            } else false
        }

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 1)
        dialog.show()
        runSearch("linux")
    }
}

// ============================================================================
// WALLHAVEN + GRADIENT + LOCAL FILES + TRANSPARENT BACKDROP BROWSER MODAL
// ============================================================================

object BackdropBrowserModal {
    private val quickTopics = listOf(
        "minimal dark", "abstract", "landscape", "amoled", "nord", "cyberpunk", "space", "geometry"
    )

    fun show(
        context: Context,
        theme: ThemeState,
        titleText: String = "Hero Backdrop",
        allowTransparent: Boolean = true,
        onPickLocalFile: (() -> Unit)? = null,
        onSelected: (BackdropSelection) -> Unit
    ) {
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
        val searchGen = AtomicInteger(0)
        // Bumped on every backdrop-tile tap so a download landing late (user cancelled
        // the dialog, or picked another wallpaper meanwhile) can be dropped instead of
        // silently overwriting the tile with a stale choice.
        var selectionTapSeq = 0
        var activeTab = 0 // 0 = Wallhaven, 1 = Gradients & Colors, 2 = Local Files

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(16)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(DatumTokens.plateColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), safeColor(theme.border))
            }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = titleText
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (allowTransparent) {
            header.addView(makeModalActionBtn(context, theme, "Transparent", accent = false) {
                dialog.dismiss()
                onSelected(BackdropSelection.Transparent)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(8) }
            })
        }
        header.addView(makeModalActionBtn(context, theme, "Theme Surface", accent = false) {
            dialog.dismiss()
            onSelected(BackdropSelection.ThemeSurface)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(8) }
        })
        header.addView(GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textPrimary), safeColor(theme.accent)),
            iconSizeDp = 16, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
        ).apply { setOnClickListener { dialog.dismiss() } })
        root.addView(header)

        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        root.addView(tabBar)

        val contentFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(12)
            }
        }
        root.addView(contentFrame)

        fun renderWallhavenTab() {
            contentFrame.removeAllViews()
            val pane = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            val searchRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val input = EditText(context).apply {
                hint = "Search Wallhaven SFW (minimal dark, abstract, space...)"
                textSize = 14f
                setSingleLine(true)
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setTextColor(safeColor(theme.textPrimary))
                setHintTextColor(safeColor(theme.textMuted))
                setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                background = GradientDrawable().apply {
                    setColor(DatumTokens.wellColor(theme))
                    cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                    setStroke(context.dp(1), safeColor(theme.border))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val searchBtn = makeModalActionBtn(context, theme, "Search", accent = true) {}
            searchRow.addView(input)
            searchRow.addView(searchBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) })
            pane.addView(searchRow)

            val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val chipScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(8) }
            }
            pane.addView(chipScroll)

            val statusTv = TextView(context).apply {
                text = "Loading landscape backdrops..."
                textSize = 12f
                setTextColor(safeColor(theme.textMuted))
                setPadding(context.dp(2), context.dp(8), 0, context.dp(6))
            }
            pane.addView(statusTv)

            val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val scroll = ScrollView(context).apply {
                addView(grid)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            pane.addView(scroll)
            contentFrame.addView(pane)

            fun runWallSearch(q: String) {
                val gen = searchGen.incrementAndGet()
                selectionTapSeq++
                statusTv.text = if (q.isBlank()) "Loading top landscape backdrops..." else "Searching \"$q\"..."
                grid.removeAllViews()

                AssetRepository.searchWallhaven(q) { res ->
                    if (gen != searchGen.get() || !dialog.isShowing) return@searchWallhaven
                    res.onFailure {
                        statusTv.text = "Wallhaven unreachable — switch to Gradients or Local Files."
                    }.onSuccess { items ->
                        if (items.isEmpty()) {
                            statusTv.text = "No results for \"$q\"."
                            return@onSuccess
                        }
                        statusTv.text = "${items.size} backdrops — click to download & apply"
                        val cols = 3
                        val gap = context.dp(10)
                        items.chunked(cols).forEach { rowItems ->
                            val row = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = gap }
                            }
                            for (i in 0 until cols) {
                                val item = rowItems.getOrNull(i)
                                if (item == null) {
                                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                                        if (i > 0) marginStart = gap
                                    })
                                    continue
                                }
                                val tileFrame = FrameLayout(context).apply {
                                    isFocusable = true
                                    val idleBg = GradientDrawable().apply {
                                        setColor(DatumTokens.wellColor(theme))
                                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                        setStroke(context.dp(1), safeColor(theme.border))
                                    }
                                    val focusedBg = GradientDrawable().apply {
                                        setColor(DatumTokens.wellColor(theme))
                                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                        setStroke(context.dp(2), safeColor(theme.accent))
                                    }
                                    background = idleBg
                                    outlineProvider = ViewOutlineProvider.BACKGROUND
                                    clipToOutline = true
                                    setOnHoverListener { v, e ->
                                        when (e.actionMasked) {
                                            MotionEvent.ACTION_HOVER_ENTER ->
                                                v.animate().scaleX(1.02f).scaleY(1.02f).setDuration(90).start()
                                            MotionEvent.ACTION_HOVER_EXIT ->
                                                v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                                        }
                                        false
                                    }
                                    setOnFocusChangeListener { v, hasFocus ->
                                        background = if (hasFocus) focusedBg else idleBg
                                        v.animate().scaleX(if (hasFocus) 1.02f else 1f)
                                            .scaleY(if (hasFocus) 1.02f else 1f).setDuration(90).start()
                                    }
                                    setOnClickListener {
                                        val myTap = ++selectionTapSeq
                                        statusTv.text = "Downloading ${item.resolution}..."
                                        AssetRepository.downloadWallhavenBackdrop(context, item) { fileName ->
                                            // Drop cancelled/stale downloads: the user may have
                                            // dismissed the dialog, switched tabs, or searched again.
                                            if (!dialog.isShowing || activeTab != 0 || myTap != selectionTapSeq) {
                                                return@downloadWallhavenBackdrop
                                            }
                                            if (fileName != null) {
                                                dialog.dismiss()
                                                onSelected(BackdropSelection.ImageFile(fileName))
                                            } else {
                                                Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
                                                statusTv.text = "Download failed — try another image."
                                            }
                                        }
                                    }
                                }
                                val iv = ImageView(context).apply {
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                }
                                val resBadge = TextView(context).apply {
                                    text = item.resolution
                                    textSize = 10f
                                    setTextColor(Color.WHITE)
                                    setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
                                    background = GradientDrawable().apply {
                                        setColor(Color.argb(150, 0, 0, 0))
                                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                    }
                                }
                                tileFrame.addView(iv, FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, context.dp(106)
                                ))
                                tileFrame.addView(resBadge, FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                                    Gravity.BOTTOM or Gravity.END
                                ).apply { setMargins(0, 0, context.dp(6), context.dp(6)) })

                                AssetRepository.fetchThumbnailBitmap(item.thumbUrl) { bmp ->
                                    if (dialog.isShowing && gen == searchGen.get() && bmp != null) iv.setImageBitmap(bmp)
                                }

                                row.addView(tileFrame, LinearLayout.LayoutParams(0, context.dp(106), 1f).apply {
                                    if (i > 0) marginStart = gap
                                })
                            }
                            grid.addView(row)
                        }
                    }
                }
            }

            quickTopics.forEach { topic ->
                chipRow.addView(makeModalActionBtn(context, theme, topic, accent = false) {
                    input.setText(topic)
                    runWallSearch(topic)
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(6) })
            }
            searchBtn.setOnClickListener { runWallSearch(input.text.toString()) }
            input.setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    runWallSearch(input.text.toString())
                    true
                } else false
            }
            runWallSearch("")
        }

        fun renderGradientTab() {
            contentFrame.removeAllViews()
            val inner = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val scroll = ScrollView(context).apply { addView(inner) }

            inner.addView(TextView(context).apply {
                text = "Splash gradients"
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(safeColor(theme.accent))
                setPadding(0, context.dp(4), 0, context.dp(8))
            })

            val gap = context.dp(8)
            BackdropPresets.gradients.chunked(4).forEach { rowPresets ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = gap }
                }
                for (i in 0 until 4) {
                    val gp = rowPresets.getOrNull(i)
                    if (gp == null) {
                        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                            if (i > 0) marginStart = gap
                        })
                        continue
                    }
                    val card = TextView(context).apply {
                        isFocusable = true
                        text = gp.name
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        gravity = Gravity.BOTTOM or Gravity.START
                        val startC = safeColor(gp.startHex)
                        val endC = safeColor(gp.endHex)
                        val blColor = Color.rgb(
                            (Color.red(startC) + Color.red(endC)) / 2,
                            (Color.green(startC) + Color.green(endC)) / 2,
                            (Color.blue(startC) + Color.blue(endC)) / 2
                        )
                        setTextColor(if (isLightColor(blColor)) DatumTokens.GROUND else Color.WHITE)
                        setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(8))
                        val idleBg = GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(startC, safeColor(gp.endHex))
                        ).apply {
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                            setStroke(context.dp(1), safeColor(theme.border))
                        }
                        val focusedBg = GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(startC, safeColor(gp.endHex))
                        ).apply {
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                            setStroke(context.dp(2), safeColor(theme.accent))
                        }
                        background = idleBg
                        setOnFocusChangeListener { _, hasFocus ->
                            background = if (hasFocus) focusedBg else idleBg
                        }
                        setOnClickListener {
                            dialog.dismiss()
                            onSelected(BackdropSelection.Gradient(gp.startHex, gp.endHex))
                        }
                    }
                    row.addView(card, LinearLayout.LayoutParams(0, context.dp(66), 1f).apply {
                        if (i > 0) marginStart = gap
                    })
                }
                inner.addView(row)
            }

            inner.addView(TextView(context).apply {
                text = "Solid tiles"
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(safeColor(theme.accent))
                setPadding(0, context.dp(10), 0, context.dp(8))
            })

            BackdropPresets.solids.chunked(4).forEach { rowSolids ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = gap }
                }
                for (i in 0 until 4) {
                    val pair = rowSolids.getOrNull(i)
                    if (pair == null) {
                        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                            if (i > 0) marginStart = gap
                        })
                        continue
                    }
                    val colInt = safeColor(pair.second)
                    val swatch = TextView(context).apply {
                        isFocusable = true
                        text = pair.first
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTextColor(if (isLightColor(colInt)) DatumTokens.GROUND else Color.WHITE)
                        val idleBg = GradientDrawable().apply {
                            setColor(colInt)
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                            setStroke(context.dp(1), safeColor(theme.border))
                        }
                        val focusedBg = GradientDrawable().apply {
                            setColor(colInt)
                            cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                            setStroke(context.dp(2), safeColor(theme.accent))
                        }
                        background = idleBg
                        setOnFocusChangeListener { _, hasFocus ->
                            background = if (hasFocus) focusedBg else idleBg
                        }
                        setOnClickListener {
                            dialog.dismiss()
                            onSelected(BackdropSelection.SolidColor(pair.second))
                        }
                    }
                    row.addView(swatch, LinearLayout.LayoutParams(0, context.dp(46), 1f).apply {
                        if (i > 0) marginStart = gap
                    })
                }
                inner.addView(row)
            }

            contentFrame.addView(scroll)
        }

        fun renderLocalTab() {
            contentFrame.removeAllViews()
            val pane = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            if (onPickLocalFile != null) {
                pane.addView(makeModalActionBtn(context, theme, "Import Image from Device Files...", accent = true) {
                    dialog.dismiss()
                    onPickLocalFile()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(12) }
                })
            }

            val localContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            val loadingTv = TextView(context).apply {
                text = "Loading cached backdrops..."
                textSize = 13f
                setTextColor(safeColor(theme.textMuted))
                setPadding(0, context.dp(12), 0, 0)
            }
            localContainer.addView(loadingTv)
            pane.addView(localContainer)
            contentFrame.addView(pane)

            val localGen = searchGen.incrementAndGet()
            AssetRepository.listSavedBackdropsAsync(context) { saved ->
                if (!dialog.isShowing || activeTab != 2 || localGen != searchGen.get()) return@listSavedBackdropsAsync
                localContainer.removeAllViews()
                if (saved.isEmpty()) {
                    localContainer.addView(TextView(context).apply {
                        text = "No cached backdrops yet. Download from Wallhaven or import a local image."
                        textSize = 13f
                        setTextColor(safeColor(theme.textMuted))
                        setPadding(0, context.dp(12), 0, 0)
                    })
                } else {
                    val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    val scroll = ScrollView(context).apply {
                        addView(grid)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                    val gap = context.dp(10)
                    saved.chunked(3).forEach { rowFiles ->
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = gap }
                        }
                        for (i in 0 until 3) {
                            val file = rowFiles.getOrNull(i)
                            if (file == null) {
                                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                                    if (i > 0) marginStart = gap
                                })
                                continue
                            }
                            val idleBg = GradientDrawable().apply {
                                setColor(safeColor(theme.canvasBg))
                                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                setStroke(context.dp(1), safeColor(theme.border))
                            }
                            val focusedBg = GradientDrawable().apply {
                                setColor(safeColor(theme.canvasBg))
                                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                                setStroke(context.dp(2), safeColor(theme.accent))
                            }
                            val iv = ImageView(context).apply {
                                isFocusable = true
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                background = idleBg
                                outlineProvider = ViewOutlineProvider.BACKGROUND
                                clipToOutline = true
                                setOnFocusChangeListener { _, hasFocus ->
                                    background = if (hasFocus) focusedBg else idleBg
                                }
                                setOnClickListener {
                                    dialog.dismiss()
                                    onSelected(BackdropSelection.ImageFile(file.name))
                                }
                            }
                            AssetRepository.loadBackdropBitmap(context, file.name, maxWidthPx = 480) { bmp ->
                                if (dialog.isShowing && activeTab == 2 && bmp != null) iv.setImageBitmap(bmp)
                            }
                            row.addView(iv, LinearLayout.LayoutParams(0, context.dp(104), 1f).apply {
                                if (i > 0) marginStart = gap
                            })
                        }
                        grid.addView(row)
                    }
                    localContainer.addView(scroll)
                }
            }
        }

        fun rebuildTabs() {
            tabBar.removeAllViews()
            val tabs = listOf("Wallhaven", "Gradients & Colors", "Local Files")
            tabs.forEachIndexed { idx, label ->
                val selected = idx == activeTab
                val btn = makeModalActionBtn(context, theme, label, accent = selected) {
                    if (activeTab != idx) {
                        searchGen.incrementAndGet()
                        selectionTapSeq++
                    }
                    activeTab = idx
                    rebuildTabs()
                    when (idx) {
                        0 -> renderWallhavenTab()
                        1 -> renderGradientTab()
                        2 -> renderLocalTab()
                    }
                }
                tabBar.addView(btn, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(8) })
            }
        }

        rebuildTabs()
        renderWallhavenTab()

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 2)
        dialog.show()
    }
}

private fun makeModalActionBtn(
    context: Context,
    theme: ThemeState,
    label: String,
    accent: Boolean,
    onClick: () -> Unit
): TextView = TextView(context).apply {
    isFocusable = true
    text = label
    textSize = 12.5f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val accentCol = safeColor(theme.accent)
    val fill = if (accent) DatumTokens.signalWashColor(theme) else DatumTokens.wellColor(theme)
    val stroke = if (accent) accentCol else safeColor(theme.border)
    val idleBg = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
        setStroke(context.dp(1), stroke)
    }
    val focusedBg = GradientDrawable().apply {
        setColor(DatumTokens.hoverPlateColor(theme))
        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
        setStroke(context.dp(2), accentCol)
    }
    setTextColor(if (accent) accentCol else safeColor(theme.textPrimary))
    setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))
    background = idleBg
    setOnFocusChangeListener { _, hasFocus ->
        background = if (hasFocus) focusedBg else idleBg
    }
    setOnClickListener { onClick() }
}

/**
 * Provides clean monochrome vector icon rendering for apps across grids, the App Drawer,
 * and the bottom tray:
 * 1. Automatically searches Iconify for the closest vector match when an app is added to a grid.
 * 2. Draws a crisp monochrome vector mask from the app's launcher icon (preferring Android 13+
 *    AdaptiveIconDrawable.monochrome or foreground layer, with edge-aware silhouette masking)
 *    whenever no online vector exists or while loading offline.
 */
object VectorMaskHelper {

    private val maskCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    fun clearCache() {
        maskCache.evictAll()
    }
    private val inFlightLookups = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    private val preferredPrefixes = listOf("simple-icons", "logos", "tabler", "lucide", "mdi", "ph", "ri", "carbon")

    fun createMaskedDrawable(
        context: Context,
        cacheKey: String,
        drawable: Drawable,
        sizePx: Int,
        tintColor: Int
    ): Drawable {
        val sz = sizePx.coerceIn(16, 256)
        val fullKey = "$cacheKey|$sz|$tintColor"
        maskCache.get(fullKey)?.let { cached ->
            if (!cached.isRecycled) return android.graphics.drawable.BitmapDrawable(context.resources, cached)
        }

        val out = runCatching {
            val bm = renderMonochromeMask(drawable, sz, tintColor)
            maskCache.put(fullKey, bm)
            bm
        }.getOrNull()

        return if (out != null) {
            android.graphics.drawable.BitmapDrawable(context.resources, out)
        } else {
            // Fallback tint must go on a private copy: `drawable` is the caller's shared
            // InstalledApp.icon instance from the catalog snapshot, and mutate() returns
            // the same instance — tinting it here would leave a sticky SRC_IN filter
            // corrupting every later render of that app icon.
            // Round-13 L-14: when constantState is null there IS no private copy — the
            // old `?: drawable.mutate()` arm tinted the caller's shared instance
            // anyway (mutate() with no constant state returns `this`). Degrade
            // gracefully instead: return the original untinted rather than corrupt
            // every future render of that icon catalog-wide.
            val privateCopy = drawable.constantState?.newDrawable()?.mutate()
            if (privateCopy != null) {
                privateCopy.setColorFilter(tintColor, android.graphics.PorterDuff.Mode.SRC_IN)
                privateCopy
            } else {
                drawable
            }
        }
    }

    private fun renderMonochromeMask(drawable: Drawable, sizePx: Int, tintColor: Int): Bitmap {
        val srcBitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(srcBitmap)
        val r = Color.red(tintColor)
        val g = Color.green(tintColor)
        val b = Color.blue(tintColor)
        val tintA = Color.alpha(tintColor) / 255f

        val adaptive = drawable as? android.graphics.drawable.AdaptiveIconDrawable

        // Fast path: native Android 13+ monochrome vector layer
        // Round-14 L-4: only on a PRIVATE copy — with no constantState there is no
        // private copy, and the old `?: adaptive.monochrome!!` arm tinted the SHARED
        // layer (the exact corruption round-13 L-14 removed from the fallback arm
        // below). Degrade to the foreground path instead of mutating shared state.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            adaptive?.monochrome?.constantState?.newDrawable()?.mutate()?.let { mono ->
                mono.setBounds(0, 0, sizePx, sizePx)
                mono.setTint(tintColor)
                mono.draw(canvas)
                return srcBitmap
            }
        }

        // Draw foreground layer alone when available to avoid solid rounded-square
        // backgrounds.
        // Round-15 R9: the `?: adaptive.foreground` / `?: drawable` fallback arms
        // (constantState null → NO private copy exists) still called setBounds on the
        // SHARED catalog instance — the same shared-instance mutation class rounds
        // 13/14 removed from the tint arms above. The shared arm now saves and
        // immediately restores the bounds around the draw, so no later render of
        // that icon observes the transient state; the private-copy arms are
        // unchanged (they own their instance outright).
        val privateTarget = if (adaptive?.foreground != null) {
            adaptive.foreground.constantState?.newDrawable()?.mutate()
        } else {
            drawable.constantState?.newDrawable()?.mutate()
        }
        if (privateTarget != null) {
            privateTarget.setBounds(0, 0, sizePx, sizePx)
            privateTarget.draw(canvas)
        } else {
            val shared = adaptive?.foreground ?: drawable
            val savedBounds = Rect(shared.bounds)
            shared.setBounds(0, 0, sizePx, sizePx)
            try {
                shared.draw(canvas)
            } finally {
                shared.bounds = savedBounds
            }
        }

        val pixels = IntArray(sizePx * sizePx)
        srcBitmap.getPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)

        // Check how opaque the icon is; if mostly opaque box, separate foreground from dominant corner color
        var opaqueCount = 0
        var borderRSum = 0.0
        var borderGSum = 0.0
        var borderBSum = 0.0
        var borderCount = 0
        for (y in 0 until sizePx) {
            for (x in 0 until sizePx) {
                val p = pixels[y * sizePx + x]
                val a = Color.alpha(p)
                if (a > 200) opaqueCount++
                if (a > 120 && (x < 2 || y < 2 || x >= sizePx - 2 || y >= sizePx - 2)) {
                    borderRSum += Color.red(p)
                    borderGSum += Color.green(p)
                    borderBSum += Color.blue(p)
                    borderCount++
                }
            }
        }
        val isSolidBox = opaqueCount > (sizePx * sizePx * 0.72f) && borderCount > 0
        val bgR = if (borderCount > 0) (borderRSum / borderCount).toInt() else 0
        val bgG = if (borderCount > 0) (borderGSum / borderCount).toInt() else 0
        val bgB = if (borderCount > 0) (borderBSum / borderCount).toInt() else 0

        val outPixels = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = Color.alpha(p)
            if (a < 24) {
                outPixels[i] = Color.TRANSPARENT
                continue
            }
            val maskAlpha: Float = if (isSolidBox) {
                // Distance from the edge background creates a crisp glyph cutout. Measured
                // as the Chebyshev per-channel distance (max abs channel diff, always ≥
                // the luminance distance) so chroma-only contrast — e.g. a crimson glyph
                // on a navy rounded square — cuts out instead of rendering as an empty
                // or blobby tile.
                val dr = kotlin.math.abs(Color.red(p) - bgR)
                val dg = kotlin.math.abs(Color.green(p) - bgG)
                val db = kotlin.math.abs(Color.blue(p) - bgB)
                val dist = maxOf(dr, dg, db) / 255.0
                ((dist - 0.14) / 0.32).toFloat().coerceIn(0f, 1f) * (a / 255f)
            } else {
                // Transparent-background icon: keep silhouette with gentle luminance boost
                val lum = luminance(p).toFloat()
                val weight = if (lum < 0.08f) 0.9f else (0.55f + 0.45f * lum).coerceIn(0f, 1f)
                (a / 255f) * weight
            }
            val finalA = (maskAlpha * tintA * 255f).toInt().coerceIn(0, 255)
            outPixels[i] = Color.argb(finalA, r, g, b)
        }
        val outBitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(outPixels, 0, sizePx, 0, 0, sizePx, sizePx)
        srcBitmap.recycle()
        return outBitmap
    }

    private fun luminance(color: Int): Double =
        (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0

    /**
     * Searches Iconify for the closest vector match for [appLabel] and applies it to the grid tile
     * at ([row], [col], [subRow], [subCol]) if it still binds [launchKey] and has no custom iconKey yet.
     */
    fun autoResolveVectorIconForTile(
        context: Context,
        store: EntropicStore,
        row: Int,
        col: Int,
        subRow: Int?,
        subCol: Int?,
        launchKey: String,
        appLabel: String
    ) {
        val cleanQuery = appLabel.trim()
        if (cleanQuery.isBlank()) return
        val cell = store.layout.grid.cellAt(row, col)
        val existingSpec = if (subRow != null && subCol != null) cell.tileAt(subRow, subCol) else cell.hero
        if (existingSpec.iconKey.isNotBlank()) return
        val lookupToken = "$row:$col:${subRow ?: -1}:${subCol ?: -1}|$launchKey"
        if (!inFlightLookups.add(lookupToken)) return

        val appCtx = context.applicationContext
        AssetRepository.searchIconify(cleanQuery, limit = 10) { result ->
            val keys = result.getOrNull().orEmpty()
            val best = pickBestMatch(cleanQuery, keys)
            if (best == null) {
                inFlightLookups.remove(lookupToken)
                return@searchIconify
            }
            AssetRepository.fetchIconifyBatch(listOf(best)) { chunk ->
                inFlightLookups.remove(lookupToken)
                val entry = chunk[best] ?: return@fetchIconifyBatch
                AssetRepository.saveIconSvgToCache(appCtx, best, entry.first, entry.second)
                store.updateLayout(recordUndo = false) { ls ->
                    val currentCell = ls.grid.cellAt(row, col)
                    val current = if (subRow != null && subCol != null) currentCell.tileAt(subRow, subCol) else currentCell.hero
                    if (current.packageName != launchKey || current.iconKey.isNotBlank()) return@updateLayout ls
                    ls.copy(grid = ls.grid.updateTile(row, col, subRow, subCol) {
                        it.copy(iconKey = best)
                    })
                }
            }
        }
    }

    private fun pickBestMatch(label: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val norm = label.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        if (norm.isBlank()) return null

        val matching = candidates.filter { key ->
            val name = key.substringAfter(':', "").lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
            name == norm || name.startsWith(norm) || name.contains(norm) || (norm.contains(name) && name.length >= 3)
        }
        return matching.maxByOrNull { key ->
            val prefix = key.substringBefore(':', "")
            val name = key.substringAfter(':', "").lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
            var score = 0
            when {
                name == norm -> score += 100
                name.startsWith(norm) -> score += 65
                name.contains(norm) -> score += 45
                norm.contains(name) && name.length >= 3 -> score += 30
            }
            val prefIdx = preferredPrefixes.indexOf(prefix)
            if (prefIdx >= 0) score += (preferredPrefixes.size - prefIdx) * 4
            score
        }
    }
}

