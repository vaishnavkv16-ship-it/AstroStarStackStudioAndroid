package com.vaishnav.astrostack

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private var photos: List<Photo> = emptyList()
    private var lastUri: Uri? = null
    private var lastMime = "image/png"
    private var mode = 0 // 0 star trail image, 1 timelapse video

    // Forward / Reverse Comet: each mode keeps its own settings (index 0 = forward, 1 = reverse)
    private class CometUi(var len: Int, var fade: Int, var opacity: Int, var head: Int, var smooth: Int, var fps: Int, var size: Int)
    private val cometCfg = arrayOf(CometUi(150, 35, 90, 130, 50, 2, 1), CometUi(150, 35, 90, 130, 50, 2, 1))
    private var cometShown = -1
    private var loadingComet = false

    // colours
    private val bg = Color.rgb(10, 15, 36)
    private val card = Color.rgb(17, 26, 64)
    private val stroke = Color.rgb(36, 48, 96)
    private val gold = Color.rgb(244, 185, 66)
    private val ink = Color.rgb(223, 230, 255)
    private val muted = Color.rgb(143, 155, 200)
    private val navy = Color.rgb(26, 37, 82)
    private val navyLine = Color.rgb(47, 63, 133)
    private val dark = Color.rgb(26, 19, 0)

    // views
    private lateinit var countText: TextView
    private lateinit var previewImage: ImageView
    private lateinit var orderSpinner: Spinner
    private lateinit var trailPanel: LinearLayout
    private lateinit var timelapsePanel: LinearLayout
    private lateinit var modeTrail: Button
    private lateinit var modeVideo: Button
    private lateinit var trailStyle: Spinner
    private lateinit var trailGap: CheckBox
    private lateinit var trailDots: Spinner
    private lateinit var trailDotsField: LinearLayout
    private lateinit var dotGapSeek: SeekBar
    private lateinit var dotGapText: TextView
    private lateinit var dotGapBox: LinearLayout
    private lateinit var trailMax: Spinner
    private lateinit var tlEffect: Spinner
    private lateinit var tlGrow: Spinner          // sub-type of Growing star trails: standard / forward comet / reverse comet
    private lateinit var tlGrowField: LinearLayout
    private lateinit var tlFps: Spinner
    private lateinit var tlSize: Spinner
    private lateinit var tlBlend: Spinner
    private lateinit var tlHold: Spinner
    private lateinit var tlDeflicker: CheckBox
    private lateinit var cometPanel: LinearLayout
    private lateinit var cometTitle: TextView
    private lateinit var cLen: SeekBar
    private lateinit var cFade: SeekBar
    private lateinit var cOpacity: SeekBar
    private lateinit var cHead: SeekBar
    private lateinit var cSmooth: SeekBar
    private lateinit var cLenText: TextView
    private lateinit var cFadeText: TextView
    private lateinit var cOpacityText: TextView
    private lateinit var cHeadText: TextView
    private lateinit var cSmoothText: TextView
    private lateinit var createButton: Button
    private lateinit var cancelButton: Button
    private lateinit var openButton: Button
    private lateinit var addButton: Button
    private lateinit var clearButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(fill: Int, line: Int = 0, radius: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(fill)
            if (line != 0) setStroke(dp(1), line)
        }

    private fun label(t: String, size: Float = 14f, color: Int = ink, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = t
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun button(t: String, primary: Boolean = false): Button =
        Button(this).apply {
            this.text = t
            isAllCaps = false
            minimumHeight = dp(48)
            textSize = if (primary) 16f else 14f
            setTextColor(if (primary) dark else ink)
            background = rounded(if (primary) gold else navy, if (primary) 0 else navyLine)
            if (primary) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun spinner(items: List<String>, selected: Int = 0): Spinner =
        Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, items).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected)
        }

    private fun seek(initial: Int, maxValue: Int = 100): SeekBar =
        SeekBar(this).apply {
            max = maxValue
            progress = initial
            progressTintList = ColorStateList.valueOf(gold)
            thumbTintList = ColorStateList.valueOf(gold)
        }

    private fun check(t: String, checked: Boolean = false): CheckBox =
        CheckBox(this).apply {
            this.text = t
            isChecked = checked
            setTextColor(ink)
            buttonTintList = ColorStateList.valueOf(gold)
        }

    private fun field(caption: String, view: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(2))
            addView(label(caption, 12f, muted))
            addView(view)
        }

    private fun cardBox(title: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, stroke)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(14), dp(10), dp(14), 0)
            }
            addView(label(title, 15f, Color.rgb(255, 216, 138), true))
        }

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        root.addView(SkyBanner(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)))

        // ---- 1 photos
        val photosCard = cardBox("1   Add your photos")
        addButton = button("📁  Add photos")
        addButton.setOnClickListener { pickPhotos() }
        clearButton = button("Clear")
        clearButton.setOnClickListener { photos = emptyList(); refreshPhotos() }
        val photoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        photoRow.addView(addButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        photoRow.addView(clearButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        photosCard.addView(photoRow)
        countText = label("No photos yet.", 13f, muted)
        photosCard.addView(countText)
        orderSpinner = spinner(listOf("Name (1, 2, 10, 100…)", "Date modified"))
        orderSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { refreshPhotos() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        photosCard.addView(field("Order of frames", orderSpinner))
        previewImage = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(5, 8, 22))
            visibility = View.GONE
        }
        photosCard.addView(previewImage, wrap().apply { topMargin = dp(10) })
        root.addView(photosCard)

        // ---- 2 make
        val makeCard = cardBox("2   Choose what to make")
        modeTrail = button("⭐ Trails")
        modeVideo = button("⏱ Timelapse")
        modeTrail.setOnClickListener { setMode(0) }
        modeVideo.setOnClickListener { setMode(1) }
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modeRow.addView(modeTrail, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(modeVideo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        makeCard.addView(modeRow, wrap().apply { topMargin = dp(8) })
        val meteorButton = button("☄️  Meteor detection & stacking", primary = true)
        meteorButton.setOnClickListener { startMeteorStack() }
        makeCard.addView(meteorButton, wrap().apply { topMargin = dp(10) })
        makeCard.addView(label("For best results, use a fixed-camera sequence with similar exposure.", 11f, muted), wrap().apply { topMargin = dp(4) })

        // star trail panel
        trailPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        trailStyle = spinner(listOf("Full trails", "Forward comet (tail behind the star)", "Reverse comet (tail in front of the star)"))
        trailGap = check("Fill gaps between frames")
        trailMax = spinner(listOf("2048 px", "3072 px", "4096 px", "6000 px", "Original size"), 2)
        trailPanel.addView(field("Style", trailStyle))
        trailPanel.addView(trailGap)
        trailDots = spinner(listOf("Continuous lines", "Dotted"))
        trailDotsField = field("Trail look (full trails only)", trailDots)
        trailPanel.addView(trailDotsField)
        dotGapSeek = seek(2, 19)      // photos left out between two dots: 1 .. 20
        dotGapText = label("", 12f, muted)
        dotGapBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        dotGapBox.addView(dotGapText, wrap().apply { topMargin = dp(6) })
        dotGapBox.addView(dotGapSeek, wrap())
        trailPanel.addView(dotGapBox)
        dotGapSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) { updateDotGapText() }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        trailDots.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { syncCometPanel() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateDotGapText()
        trailPanel.addView(field("Picture size (smaller uses less memory)", trailMax))
        makeCard.addView(trailPanel)

        // timelapse panel
        timelapsePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tlEffect = spinner(listOf("Normal timelapse", "Growing star trails"))
        tlGrow = spinner(listOf("Standard growing trails", "Forward comet", "Reverse comet"))
        tlSize = spinner(listOf("720p (HD)", "1080p (Full HD)", "4K (Ultra HD)"), 1)
        tlFps = spinner(listOf("12 fps", "24 fps", "30 fps", "60 fps"), 1)
        tlBlend = spinner(listOf("Off", "Light (2 frames)", "Medium (3 frames)", "Strong (5 frames)"))
        tlHold = spinner(listOf("0 s", "1 s", "2 s", "3 s", "5 s"), 2)
        tlDeflicker = check("Deflicker (smooth brightness changes)")
        timelapsePanel.addView(field("Effect", tlEffect))
        tlGrowField = field("Growing trails type", tlGrow)
        tlGrowField.visibility = View.GONE
        timelapsePanel.addView(tlGrowField)
        timelapsePanel.addView(field("Timelapse video size", tlSize))
        timelapsePanel.addView(field("Speed", tlFps))
        timelapsePanel.addView(field("Smoothing (normal timelapse)", tlBlend))
        timelapsePanel.addView(field("Hold the finished trail at the end", tlHold))
        timelapsePanel.addView(tlDeflicker)
        makeCard.addView(timelapsePanel)
        // forward / reverse comet settings (shown only when one of those two is chosen)
        cometPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        cometTitle = label("Comet settings", 13f, Color.rgb(255, 216, 138), true).apply { setPadding(0, dp(10), 0, 0) }
        cometPanel.addView(cometTitle)
        cLen = seek(140, 290); cLenText = label("", 12f, muted)
        cFade = seek(35); cFadeText = label("", 12f, muted)
        cOpacity = seek(90); cOpacityText = label("", 12f, muted)
        cHead = seek(130, 200); cHeadText = label("", 12f, muted)
        cSmooth = seek(50); cSmoothText = label("", 12f, muted)
        cometRow(cLen, cLenText) { "Trail length: ${it + 10} frames" }
        cometRow(cFade, cFadeText) { "Fade strength: $it %  (higher = tail fades sooner)" }
        cometRow(cOpacity, cOpacityText) { "Tail opacity: $it %" }
        cometRow(cHead, cHeadText) { "Head brightness: $it %" }
        cometRow(cSmooth, cSmoothText) { "Trail smoothness: $it %  (joins the gaps between star positions)" }
        makeCard.addView(cometPanel)
        loadCometPrefs()
        val cometChanged = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { syncCometPanel() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        trailStyle.onItemSelectedListener = cometChanged
        tlEffect.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                tlGrowField.visibility = if (position == 1) View.VISIBLE else View.GONE
                syncCometPanel()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        tlGrow.onItemSelectedListener = cometChanged

        createButton = button("✨  Create", primary = true)
        createButton.setOnClickListener { startMain() }
        makeCard.addView(createButton, wrap().apply { topMargin = dp(14) })
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(gold)
        }
        makeCard.addView(progressBar, wrap().apply { topMargin = dp(10) })
        statusText = label("Ready.", 13f, muted)
        makeCard.addView(statusText)
        cancelButton = button("Cancel")
        cancelButton.isEnabled = false
        cancelButton.setOnClickListener { JobRunner.cancel(); statusText.text = "Cancelling…" }
        openButton = button("📂  Open result")
        openButton.visibility = View.GONE
        openButton.setOnClickListener { openResult() }
        val endRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        endRow.addView(openButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        endRow.addView(cancelButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        makeCard.addView(endRow, wrap().apply { topMargin = dp(8) })
        root.addView(makeCard)

        val footer = label("Created by Vaishnav KV", 12f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(24))
        }
        root.addView(footer, wrap())

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        // Android 15+ draws apps edge-to-edge; pad the content so nothing hides under the system bars.
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                root.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(scroll)
        setMode(0)
        restoreLastResult()
    }

    private fun cometRow(bar: SeekBar, text: TextView, fmt: (Int) -> String) {
        text.text = fmt(bar.progress)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { text.text = fmt(progress) }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) { if (fromUserSave) saveCometUi(cometShown) }
        })
        cometPanel.addView(text)
        cometPanel.addView(bar)
    }

    private val fromUserSave get() = !loadingComet

    /** 0 normal, 1 growing trails, 2 forward comet, 3 reverse comet (comets are a sub-type of Growing star trails). */
    private fun tlEffectCode(): Int = if (tlEffect.selectedItemPosition == 0) 0 else 1 + tlGrow.selectedItemPosition

    /** 0 = Forward Comet, 1 = Reverse Comet, -1 = neither is selected right now. */
    private fun cometIndex(): Int = when (mode) {
        0 -> trailStyle.selectedItemPosition - 1
        1 -> tlEffectCode() - 2
        else -> -1
    }.let { if (it in 0..1) it else -1 }

    private fun loadCometPrefs() {
        val sp = getSharedPreferences("comet", MODE_PRIVATE)
        for (i in 0..1) {
            val c = cometCfg[i]
            c.len = sp.getInt("${i}_len", c.len).coerceIn(10, 300)
            c.fade = sp.getInt("${i}_fade", c.fade).coerceIn(0, 100)
            c.opacity = sp.getInt("${i}_op", c.opacity).coerceIn(0, 100)
            c.head = sp.getInt("${i}_head", c.head).coerceIn(0, 200)
            c.smooth = sp.getInt("${i}_smooth", c.smooth).coerceIn(0, 100)
            c.fps = sp.getInt("${i}_fps", c.fps).coerceIn(0, 3)
            c.size = sp.getInt("${i}_size", c.size).coerceIn(0, 2)
        }
    }

    /** Copies the controls into the settings of comet mode [i] and remembers them. */
    private fun saveCometUi(i: Int) {
        if (i !in 0..1 || loadingComet) return
        val c = cometCfg[i]
        c.len = cLen.progress + 10
        c.fade = cFade.progress
        c.opacity = cOpacity.progress
        c.head = cHead.progress
        c.smooth = cSmooth.progress
        if (mode == 1) {
            c.fps = tlFps.selectedItemPosition
            c.size = tlSize.selectedItemPosition
        }
        getSharedPreferences("comet", MODE_PRIVATE).edit()
            .putInt("${i}_len", c.len).putInt("${i}_fade", c.fade).putInt("${i}_op", c.opacity)
            .putInt("${i}_head", c.head).putInt("${i}_smooth", c.smooth)
            .putInt("${i}_fps", c.fps).putInt("${i}_size", c.size).apply()
    }

    /** Shows the comet controls for the chosen mode, swapping in that mode's own settings, speed and size. */
    private fun updateDotGapText() {
        val gap = dotGapSeek.progress + 1
        dotGapText.text = "Gap between dots: " + gap + (if (gap == 1) " photo" else " photos") + " left out between two dots  (more = wider spacing)"
    }

    private fun syncCometPanel() {
        val idx = cometIndex()
        trailDotsField.visibility = if (trailStyle.selectedItemPosition == 0) View.VISIBLE else View.GONE
        dotGapBox.visibility = if (trailStyle.selectedItemPosition == 0 && trailDots.selectedItemPosition == 1) View.VISIBLE else View.GONE
        if (cometShown != idx) {
            saveCometUi(cometShown)
            cometShown = idx
            if (idx >= 0) {
                loadingComet = true
                val c = cometCfg[idx]
                cLen.progress = c.len - 10
                cFade.progress = c.fade
                cOpacity.progress = c.opacity
                cHead.progress = c.head
                cSmooth.progress = c.smooth
                if (mode == 1) {
                    tlFps.setSelection(c.fps)
                    tlSize.setSelection(c.size)
                }
                loadingComet = false
            }
        }
        cometPanel.visibility = if (idx >= 0) View.VISIBLE else View.GONE
        if (idx >= 0) cometTitle.text = if (idx == 0) "Forward comet settings" else "Reverse comet settings"
    }

    private fun cometSettings(i: Int): CometSettings {
        saveCometUi(i)
        val c = cometCfg[i]
        return CometSettings(c.len, c.fade / 100f, c.opacity / 100f, c.head / 100f, c.smooth / 100f)
    }

    private fun styleMode(b: Button, active: Boolean) {
        b.background = rounded(if (active) gold else navy, if (active) 0 else navyLine)
        b.setTextColor(if (active) dark else ink)
    }

    private fun setMode(m: Int) {
        saveCometUi(cometShown)
        mode = m
        trailPanel.visibility = if (m == 0) View.VISIBLE else View.GONE
        timelapsePanel.visibility = if (m == 1) View.VISIBLE else View.GONE
        styleMode(modeTrail, m == 0)
        styleMode(modeVideo, m == 1)
        syncCometPanel()
        createButton.text = when (m) {
            0 -> "✨  Create star trail image"
            else -> "🎬  Render timelapse video"
        }
    }

    // ---------------------------------------------------------------- photos
    private fun pickPhotos() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/octet-stream"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        } else {
            data.data?.let { uris.add(it) }
        }
        statusText.text = "Reading photo names…"
        Thread {
            val known = photos.map { it.uri.toString() }.toHashSet()
            val added = uris.filter { known.add(it.toString()) }.map { Media.describe(applicationContext, it) }
            ui.post {
                photos = photos + added
                refreshPhotos()
                statusText.text = "Ready."
            }
        }.start()
    }

    private fun refreshPhotos() {
        photos = Media.sortPhotos(photos, orderSpinner.selectedItemPosition == 1)
        countText.text = when {
            photos.isEmpty() -> "No photos yet."
            else -> "${photos.size} photos · first: ${photos.first().name} · last: ${photos.last().name}"
        }
        if (photos.isEmpty()) {
            previewImage.visibility = View.GONE
            return
        }
        val first = photos.first()
        Thread {
            try {
                val bmp = Media.decode(applicationContext, first.uri, maxSide = 900)
                ui.post { previewImage.setImageBitmap(bmp); previewImage.visibility = View.VISIBLE }
            } catch (e: Exception) {
                ui.post { previewImage.visibility = View.GONE }
            }
        }.start()
    }

    // ---------------------------------------------------------------- jobs
    private fun setBusy(busy: Boolean) {
        createButton.isEnabled = !busy
        addButton.isEnabled = !busy
        clearButton.isEnabled = !busy
        cancelButton.isEnabled = busy
    }

    /** Hands [work] to the foreground service, so it keeps running when the app is minimised. */
    private fun launchJob(kind: String, title: String, profile: String = kind, work: (Progress, () -> Boolean) -> JobResult) {
        if (JobRunner.running) return
        jobProfile = profile
        jobPhotoCount = photos.size
        askNotificationPermission()
        openButton.visibility = View.GONE
        setBusy(true)
        progressBar.progress = 0
        statusText.text = "Starting…  " + estimateText(profile, photos.size)
        if (!JobRunner.start(applicationContext, kind, title, work)) setBusy(false)
    }

    private var jobProfile = ""
    private var jobPhotoCount = 0

    /** Time guess from the speed of the previous run of the same kind on this phone (never a made-up number). */
    private fun estimateText(profile: String, count: Int): String {
        val perPhoto = getSharedPreferences("speed", MODE_PRIVATE).getLong(profile, 0L)
        if (perPhoto <= 0L || count <= 0) return "No time estimate yet: the first run of each kind measures this phone's speed."
        return "Rough estimate from your last similar run: about " + ProcessingStats.duration(perPhoto * count) + " in total."
    }

    private fun rememberSpeed(ok: Boolean) {
        val s = JobRunner.stats.snapshot()
        if (!ok || jobPhotoCount <= 0 || jobProfile.isEmpty() || s.elapsedMs < 2000) return
        getSharedPreferences("speed", MODE_PRIVATE).edit().putLong(jobProfile, s.elapsedMs / jobPhotoCount).apply()
    }

    private fun outputSize(uri: Uri?): String {
        if (uri == null) return ""
        return try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val b = c.getLong(0)
                    if (b >= 1_048_576L) String.format(java.util.Locale.US, "%.1f MB", b / 1_048_576.0) else (b / 1024).toString() + " KB"
                } else ""
            } ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    private val jobListener = object : JobRunner.Listener {
        override fun onProgress(done: Int, total: Int, message: String) {
            setBusy(true)
            progressBar.progress = if (total > 0) done * 100 / total else 0
            statusText.text = message + "\n" + JobRunner.stats.line()
        }

        override fun onFinished(result: JobResult) {
            deliver(result)
        }
    }

    override fun onStart() {
        super.onStart()
        JobRunner.attach(jobListener)
    }

    override fun onStop() {
        JobRunner.detach(jobListener)
        super.onStop()
    }

    @Suppress("UNCHECKED_CAST")
    private fun deliver(r: JobResult) {
        when {
            !r.ok -> finishFail(r.error ?: RuntimeException(r.message))
            else -> {
                rememberSpeed(true)
                val size = outputSize(r.uri)
                val extra = JobRunner.stats.summary() + (if (size.isNotEmpty()) "  ·  file " + size else "") + "\nMode: " + JobRunner.title
                finishOk(r.uri!!, r.mime ?: "image/png", r.message + "\n" + extra, r.preview)
            }
        }
    }

    private fun restoreLastResult() {
        val sp = getSharedPreferences("last", MODE_PRIVATE)
        val u = sp.getString("uri", null) ?: return
        lastUri = Uri.parse(u)
        lastMime = sp.getString("mime", "image/png") ?: "image/png"
        statusText.text = "Last result: " + (sp.getString("msg", "") ?: "")
        openButton.visibility = View.VISIBLE
    }

    private fun startMain() {
        when (mode) {
            0 -> startTrails()
            else -> startTimelapse()
        }
    }

    private fun needPhotos(min: Int): Boolean {
        if (photos.size < min) {
            Toast.makeText(this, if (min > 1) "Add at least $min photos first" else "Add some photos first", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun startMeteorStack() {
        if (!needPhotos(2)) return
        val list = photos.toList()
        val ctx = applicationContext
        launchJob("image", "Detecting and stacking meteors", "meteor_2048") { progress, cancelled ->
            var baseBitmap: Bitmap? = null
            try {
                progress(0, list.size, "Loading reference sky…")
                baseBitmap = Media.decode(ctx, list[0].uri, maxSide = 2048)
                val w = baseBitmap.width
                val h = baseBitmap.height
                val base = IntArray(w * h)
                baseBitmap.getPixels(base, 0, w, 0, 0, w, h)
                baseBitmap.recycle()
                baseBitmap = null
                val session = MeteorStacker.Session(base, w, h)
                var skipped = 0
                for (i in 1 until list.size) {
                    if (cancelled()) throw CancelledException()
                    try {
                        val bmp = Media.decode(ctx, list[i].uri, maxSide = 2048)
                        val scaled = if (bmp.width == w && bmp.height == h) bmp else Bitmap.createScaledBitmap(bmp, w, h, true).also { if (it !== bmp) bmp.recycle() }
                        val px = IntArray(w * h)
                        scaled.getPixels(px, 0, w, 0, 0, w, h)
                        scaled.recycle()
                        session.addFrame(px)
                    } catch (e: CancelledException) { throw e } catch (_: Exception) { skipped++ }
                    progress(i, list.size, "Detecting meteors: ${i + 1}/${list.size}…")
                }
                if (cancelled()) throw CancelledException()
                val result = session.result()
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                out.setPixels(result.pixels, 0, w, 0, 0, w, h)
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val uri = Media.savePng(ctx, out, "MeteorStack_$stamp")
                val count = result.detections.size
                val note = if (count == 0) "No clear meteor candidates found; check alignment or try a different sequence." else "Detected $count meteor candidate(s)."
                JobResult.saved("image", uri, "image/png", "✔ Meteor composite saved. $note" + skippedNote(skipped), out)
            } finally {
                baseBitmap?.recycle()
            }
        }
    }

    private fun startTrails() {
        if (!needPhotos(1)) return
        val cometIdx = cometIndex()
        val o = TrailOptions(
            cometMode = if (cometIdx >= 0) cometIdx + 1 else 0,
            cometSettings = if (cometIdx >= 0) cometSettings(cometIdx) else null,
            gapFill = trailGap.isChecked,
            maxSide = intArrayOf(2048, 3072, 4096, 6000, 0)[trailMax.selectedItemPosition],
            dotEvery = if (cometIdx >= 0 || trailDots.selectedItemPosition == 0) 1 else dotGapSeek.progress + 2
        )
        val list = photos
        val ctx = applicationContext
        launchJob("trail", "Creating star trail", "trail_${o.cometMode}_${trailMax.selectedItemPosition}") { progress, cancelled ->
            val r = Jobs.makeStarTrail(ctx, list, o, progress, cancelled)
            JobResult.saved("trail", r.uri, "image/png", "✔ Saved to Pictures/AstroStarStack" + skippedNote(r.skipped), r.preview)
        }
    }

    private fun timelapseOptions(): TimelapseOptions {
        val boxes = arrayOf(intArrayOf(1280, 720), intArrayOf(1920, 1080), intArrayOf(3840, 2160))
        val box = boxes[tlSize.selectedItemPosition]
        return TimelapseOptions(
            effect = tlEffectCode(),
            fps = intArrayOf(12, 24, 30, 60)[tlFps.selectedItemPosition],
            boxW = box[0],
            boxH = box[1],
            deflicker = tlDeflicker.isChecked,
            blend = intArrayOf(1, 2, 3, 5)[tlBlend.selectedItemPosition],
            holdSeconds = intArrayOf(0, 1, 2, 3, 5)[tlHold.selectedItemPosition],
            cometSettings = if (tlEffectCode() >= 2) cometSettings(tlEffectCode() - 2) else null
        )
    }

    private fun startTimelapse() {
        if (!needPhotos(2)) return
        runTimelapse()
    }

    private fun runTimelapse() {
        val o = timelapseOptions()
        val list = photos
        val ctx = applicationContext
        launchJob("video", "Rendering timelapse", "video_${o.effect}_${tlSize.selectedItemPosition}_${o.fps}") { progress, cancelled ->
            val r = Jobs.makeTimelapse(ctx, list, o, progress, cancelled)
            JobResult.saved("video", r.uri, "video/mp4", "✔ Saved to Movies/AstroStarStack (${r.width}×${r.height})" + skippedNote(r.skipped))
        }
    }

    // ---------------------------------------------------------------- results
    private fun skippedNote(n: Int) = if (n > 0) " · $n photo(s) could not be opened" else ""

    private fun finishOk(uri: Uri, mime: String, message: String, preview: Bitmap?) {
        setBusy(false)
        progressBar.progress = 100
        statusText.text = message
        lastUri = uri
        lastMime = mime
        getSharedPreferences("last", MODE_PRIVATE).edit()
            .putString("uri", uri.toString()).putString("mime", mime).putString("msg", message).apply()
        openButton.visibility = View.VISIBLE
        if (preview != null) {
            previewImage.setImageBitmap(preview)
            previewImage.visibility = View.VISIBLE
        }
    }

    private fun finishFail(t: Throwable) {
        setBusy(false)
        progressBar.progress = 0
        statusText.text = when {
            t is CancelledException -> "Cancelled."
            t is OutOfMemoryError -> "Not enough memory. Choose a smaller picture or video size, or fewer smoothing frames."
            else -> "Error: " + (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun openResult() {
        val uri = lastUri ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, lastMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No app found to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val REQ_PICK = 1001
    }
}
