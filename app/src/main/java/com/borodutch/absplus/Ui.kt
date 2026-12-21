package com.borodutch.absplus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import com.google.android.material.R as M

/** Covers from the server (resized to 400px webp), cached in memory and on disk. */
object Covers {
    private val mem = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(k: String, b: Bitmap) = b.byteCount
    }
    private val pool = Executors.newFixedThreadPool(4)
    private val missing = java.util.Collections.synchronizedSet(HashSet<String>()) // no cover on the server (this run only)

    private val pending = HashMap<String, MutableList<Pair<java.lang.ref.WeakReference<ImageView>, Any>>>()

    private data class Binding(val epoch: Long, val id: String)
    fun isBound(iv: ImageView, id: String) = iv.tag == Binding(Abs.mediaEpoch, id)

    fun load(iv: ImageView, id: String) {
        val epoch = Abs.mediaEpoch
        val (server, owner) = Abs.inSession(epoch) { Abs.server to Abs.mediaDir.path }
        iv.tag = Binding(epoch, id)
        // A distinct bind token also protects against A → B → A reuse and server switches.
        val binding = Any()
        iv.setTag(R.id.cover_request, binding)
        if (server.isBlank() || id.isBlank()) { iv.setImageResource(R.drawable.i_auto_stories); iv.contentDescription = iv.context.getString(R.string.cover_none); return }
        val key = "$epoch|$owner|$id"
        mem.get(key)?.let { iv.setImageBitmap(it); iv.contentDescription = iv.context.getString(R.string.cover); return }
        iv.setImageResource(R.drawable.i_auto_stories)
        iv.contentDescription = iv.context.getString(R.string.cover_loading)
        if (key in missing) { iv.contentDescription = iv.context.getString(R.string.cover_none); return }
        synchronized(pending) {
            val waiting = pending[key]
            if (waiting != null) { waiting += java.lang.ref.WeakReference(iv) to binding; return }
            pending[key] = mutableListOf(java.lang.ref.WeakReference(iv) to binding)
        }
        val dir = File(iv.context.cacheDir, "account-covers/" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(owner.toByteArray()).joinToString("") { "%02x".format(it) })
        pool.execute {
            val active = synchronized(pending) { pending[key]?.any { (ref, token) -> ref.get()?.let { it.getTag(R.id.cover_request) === token } == true } == true }
            if (!active || epoch != Abs.mediaEpoch) { synchronized(pending) { pending.remove(key) }; return@execute }
            val b = runCatching {
                val f = File(dir, id)
                var bitmap = if (f.length() > 0L) BitmapFactory.decodeFile(f.path) else null
                if (bitmap == null) {
                    dir.mkdirs()
                    val tmp = File.createTempFile("cover", ".tmp", dir)
                    val c = URL("$server/api/items/$id/cover?width=400&format=webp").openConnection() as HttpURLConnection
                    try {
                        Abs.checkSession(epoch)
                        c.instanceFollowRedirects = false
                        c.connectTimeout = 10_000; c.readTimeout = 15_000
                        if (c.responseCode == 200) {
                            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                            bitmap = BitmapFactory.decodeFile(tmp.path)
                            if (bitmap != null) Abs.inSession(epoch) { tmp.renameTo(f) }
                        } else if (c.responseCode == 404) Abs.inSession(epoch) { missing += key }
                    } finally { c.disconnect(); tmp.delete() }
                }
                bitmap
            }.getOrNull()
            if (b != null) runCatching { Abs.inSession(epoch) { mem.put(key, b) } }
            val targets = synchronized(pending) { pending.remove(key).orEmpty() }
            targets.forEach { (ref, token) -> ref.get()?.let { target ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (epoch == Abs.mediaEpoch && target.tag == Binding(epoch, id) && target.getTag(R.id.cover_request) === token) {
                        if (b != null) { target.setImageBitmap(b); target.contentDescription = target.context.getString(R.string.cover) }
                        else target.contentDescription = target.context.getString(if (key in missing) R.string.cover_none else R.string.cover_unavailable)
                    }
                }
            } }
        }
    }

}

/** Rounded cover image; height = width * ratio (ratio 0 = natural size). */
class Cover(c: Context, private val ratio: Float = 1f) : ShapeableImageView(c) {
    init {
        scaleType = ScaleType.CENTER_CROP
        shapeAppearanceModel = ShapeAppearanceModel().withCornerSize(c.dp(8).toFloat())
        setBackgroundColor(c.color(M.attr.colorSurfaceContainerHighest))
    }

    override fun onMeasure(w: Int, h: Int) {
        if (ratio == 0f) return super.onMeasure(w, h)
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * ratio).toInt())
    }
}

class Rv(private val n: () -> Int, private val make: (ViewGroup) -> View, private val bind: (View, Int) -> Unit) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = n()
    override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(make(p)) {}
    override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) = bind(h.itemView, i)
}

fun Context.dp(x: Int) = (x * resources.displayMetrics.density).toInt()
fun Context.color(attr: Int) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.data
fun Context.res(attr: Int) = TypedValue().also { theme.resolveAttribute(attr, it, true) }.resourceId

fun Context.text(s: CharSequence, appearance: Int = M.attr.textAppearanceBodyMedium, lines: Int = 0, muted: Boolean = false) =
    TextView(this).apply {
        setTextAppearance(res(appearance))
        text = s
        if (muted) setTextColor(color(M.attr.colorOnSurfaceVariant))
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

fun Context.icon(id: Int, description: String, style: Int = M.attr.materialIconButtonStyle, f: () -> Unit) =
    MaterialButton(this, null, style).apply {
        icon = ContextCompat.getDrawable(context, id)
        contentDescription = description
        setOnClickListener { f() }
    }

fun Context.button(s: String, iconId: Int = 0, style: Int = M.attr.materialButtonStyle, f: () -> Unit) =
    MaterialButton(this, null, style).apply {
        text = s
        if (iconId != 0) icon = ContextCompat.getDrawable(context, iconId)
        setOnClickListener { f() }
    }

fun Context.col(vararg v: View, pad: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    v.forEach { addView(it) }
}

fun Context.row(vararg v: View) = LinearLayout(this).apply {
    gravity = android.view.Gravity.CENTER_VERTICAL
    v.forEach { addView(it) }
}

fun <T : View> T.lp(w: Int = -1, h: Int = -2, weight: Float = 0f, m: Int = 0): T = apply {
    layoutParams = LinearLayout.LayoutParams(w, h, weight).apply { val px = context.dp(m); setMargins(px, px, px, px) }
}

fun <T : View> T.pad(h: Int, v: Int = h): T = apply { setPadding(context.dp(h), context.dp(v), context.dp(h), context.dp(v)) }

/** The message to show for [e], in the user's language when it is one of ours. */
fun Context.errorText(e: Throwable): String = when (e) {
    is Failure -> getString(e.res)
    is Expired -> getString(R.string.err_expired)
    is HttpErr -> when (e.code) {
        401 -> getString(R.string.err_unauthorized)
        403 -> getString(R.string.err_forbidden)
        else -> getString(R.string.err_http, e.code)
    }
    is javax.net.ssl.SSLException -> getString(if (certificateFailure(e)) R.string.err_tls else R.string.err_unreachable)
    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException,
    is java.net.SocketTimeoutException -> getString(R.string.err_unreachable)
    else -> e.message ?: e.toString()
}

/** A rejected certificate or host name. Other TLS errors, handshake ones included, are usually dropped connections. */
fun certificateFailure(e: Throwable) = e is javax.net.ssl.SSLPeerUnverifiedException || e is javax.net.ssl.SSLException &&
    generateSequence(e.cause) { it.cause }.take(16).any { it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException }

// --- layouts that follow their own width, so rotating, folding or resizing the window needs no rebuild

/** Window at least 600dp wide (tablet, unfolded foldable, wide split screen): navigation rail and bigger tiles. */
fun Context.wide() = resources.configuration.screenWidthDp >= 600

/** Pads a scrolling page so its content stays at most [max] px wide in the middle of a wider window, while it still
 * scrolls edge to edge (iOS's readable()). Phones are narrower than any [max] used, so it changes nothing there. */
private fun View.cap(widthSpec: Int, max: Int) {
    val side = ((View.MeasureSpec.getSize(widthSpec) - max) / 2).coerceAtLeast(0)
    if (paddingStart != side || paddingEnd != side) setPaddingRelative(side, paddingTop, side, paddingBottom)
}

fun Context.page(v: View, max: Int = 640) = object : androidx.core.widget.NestedScrollView(this) {
    override fun onMeasure(w: Int, h: Int) { cap(w, dp(max)); super.onMeasure(w, h) }
}.apply { clipToPadding = false; addView(v) }

fun Context.list(max: Int) = object : RecyclerView(this) {
    override fun onMeasure(w: Int, h: Int) { cap(w, dp(max)); super.onMeasure(w, h) }
}.apply { clipToPadding = false }

/** A row while [side] says so for its width, otherwise a column; [flip] resizes and realigns the children whenever
 * the width or the answer changes. It decides while measuring, so rotating or folding needs no rebuild. */
class Flip(c: Context, private val side: (width: Int) -> Boolean, private val flip: Flip.(side: Boolean, width: Int) -> Unit) : LinearLayout(c) {
    private var last: Triple<Int, Boolean, Int>? = null
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val s = side(width)
        val key = Triple(width, s, resources.configuration.screenHeightDp) // [flip] may size by the window's height
        if (last != key) {
            last = key
            orientation = if (s) HORIZONTAL else VERTICAL
            flip(s, width)
        }
        super.onMeasure(w, h)
    }
}

/** Children in two equal columns when at least [min] px wide, otherwise in one (iOS's recently played grid). */
class Columns(c: Context, private val min: Int) : ViewGroup(c) {
    private var n = 1
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        n = if (width >= min && childCount > 1) 2 else 1 // one child (the empty message) keeps the whole width
        val spec = MeasureSpec.makeMeasureSpec(width / n, MeasureSpec.EXACTLY)
        var height = 0
        var row = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i).apply { measure(spec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            row = maxOf(row, v.measuredHeight)
            if (i % n == n - 1 || i == childCount - 1) { height += row; row = 0 }
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = (r - l) / n
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var y = 0
        for (start in 0 until childCount step n) {
            val row = (start until minOf(start + n, childCount)).map(::getChildAt)
            row.forEachIndexed { k, v ->
                val x = if (rtl) (r - l) - (k + 1) * cw else k * cw
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            }
            y += row.maxOf { it.measuredHeight }
        }
    }
}

/** *Send feedback*: the email, worded as on iOS. Only the app, the system, the device model and the language go in,
 * never the server, the account or anything from a library. */
class Feedback(val subject: String, val body: String, val url: String, val text: String)

const val SUPPORT = "absplus@borodutch.com"

fun feedback(platform: String, version: String, build: String, os: String, device: String, language: String): Feedback {
    val subject = "ABS+ feedback ($platform $version)"
    val details = "App: ABS+ $platform $version ($build)\nSystem: $os\nDevice: $device\nLanguage: $language\n"
    val body = "\n\n--\n$details" // two empty lines to write in
    val url = "mailto:$SUPPORT?subject=${android.net.Uri.encode(subject)}&body=${android.net.Uri.encode(body.replace("\n", "\r\n"))}"
    return Feedback(subject, body, url, "To: $SUPPORT\nSubject: $subject\n\n$details")
}

/** Opens the mail app with the email written. With none, the address and details go on the clipboard and a toast says so. */
fun Context.sendFeedback() {
    val v = packageManager.getPackageInfo(packageName, 0)
    val mail = feedback("Android", v.versionName ?: "", v.longVersionCode.toString(), "Android ${android.os.Build.VERSION.RELEASE}",
        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", resources.configuration.locales[0].toLanguageTag())
    try {
        startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse(mail.url))
            .putExtra(android.content.Intent.EXTRA_SUBJECT, mail.subject)
            .putExtra(android.content.Intent.EXTRA_TEXT, mail.body))
    } catch (_: android.content.ActivityNotFoundException) {
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText(mail.subject, mail.text))
        android.widget.Toast.makeText(this, R.string.feedback_copied, android.widget.Toast.LENGTH_LONG).show()
    }
}
