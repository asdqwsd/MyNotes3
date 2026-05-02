package com.example.mynotes

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*

class StickyNoteView(context: Context) : FrameLayout(context) {

    // ==========================================
    // DURUM DEĞİŞKENLERİ
    // ==========================================
    private var isExpanded = false
    // Başlangıç konumu — addStickyNote() tarafından dışarıdan set edilir
    var pinX = 0f
    var pinY = 0f
    private var noteWidth = 700
    private var noteHeight = 550

    var onDeleteRequest: (() -> Unit)? = null

    // ==========================================
    // MİNİ ÇİZİM CANVAS'I
    // ==========================================
    private val miniCanvas = object : View(context) {
        private val strokes = mutableListOf<Pair<Path, Paint>>()
        private val undoStack = mutableListOf<Pair<Path, Paint>>()
        private var currentPath = Path()
        private var lastX = 0f
        private var lastY = 0f

        private val penPaint = Paint().apply {
            color = Color.parseColor("#1A237E")
            strokeWidth = 4f
            style = Paint.Style.STROKE
            isAntiAlias = true
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        // Arkaplan kağıt görünümü için
        private val linePaint = Paint().apply {
            color = Color.parseColor("#E8EAF6")
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }

        // Şeffaf bitmap — kaydetmek için
        private var saveBitmap: Bitmap? = null
        private var saveCanvas: Canvas? = null

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) {
                saveBitmap?.recycle()
                saveBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                saveCanvas = Canvas(saveBitmap!!)
            }
        }

        override fun onDraw(canvas: Canvas) {
            // Yatay çizgiler — not kağıdı hissi
            var lineY = 60f
            while (lineY < height) {
                canvas.drawLine(16f, lineY, width - 16f, lineY, linePaint)
                lineY += 48f
            }

            // Kaydedilmiş stroke'lar
            for ((path, paint) in strokes) canvas.drawPath(path, paint)

            // Şu an çizilen path
            canvas.drawPath(currentPath, penPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    currentPath = Path()
                    currentPath.moveTo(x, y)
                    lastX = x; lastY = y
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = (x + lastX) / 2f
                    val my = (y + lastY) / 2f
                    currentPath.quadTo(lastX, lastY, mx, my)
                    lastX = x; lastY = y
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    currentPath.lineTo(x, y)
                    val savedPaint = Paint(penPaint)
                    val savedPath = Path(currentPath)
                    strokes.add(Pair(savedPath, savedPaint))
                    undoStack.clear()
                    currentPath.reset()
                    invalidate()
                }
            }
            return true
        }

        fun undo() {
            if (strokes.isNotEmpty()) {
                undoStack.add(strokes.removeAt(strokes.size - 1))
                invalidate()
            }
        }

        fun clear() {
            strokes.clear()
            undoStack.clear()
            currentPath.reset()
            invalidate()
        }

        fun isEmpty() = strokes.isEmpty()

        // Mevcut çizimlerin snapshot'ını döndürür
        fun getSnapshot(): Bitmap? {
            val bmp = Bitmap.createBitmap(
                width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888
            )
            val c = Canvas(bmp)
            draw(c)
            return bmp
        }

        // Kaydedilmiş bitmap'i geri yükle
        fun loadSnapshot(bmp: Bitmap) {
            strokes.clear()
            // Bitmap'i tek stroke gibi değil, arka plan olarak çiz
            val bgPaint = Paint()
            val bgPath = Path().apply { addRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), Path.Direction.CW) }
            // Basit çözüm: bitmap'i özel bir "BitmapStroke" olarak sakla
            val bitmapPaint = Paint().apply { }
            post {
                saveCanvas?.drawBitmap(bmp, 0f, 0f, bgPaint)
                invalidate()
            }
        }
    }

    // ==========================================
    // PIN (KAPALI) GÖRÜNÜMÜ
    // ==========================================
    private val pinView = object : View(context) {
        private val bodyPaint = Paint().apply {
            color = Color.parseColor("#FFD600")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val foldPaint = Paint().apply {
            color = Color.parseColor("#F9A825")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#F57F17")
            style = Paint.Style.STROKE
            strokeWidth = 3f
            isAntiAlias = true
        }
        private val linePaint = Paint().apply {
            color = Color.parseColor("#F57F17")
            style = Paint.Style.STROKE
            strokeWidth = 4f
            alpha = 140
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
        private val plusPaint = Paint().apply {
            color = Color.parseColor("#5D4037")
            textSize = 26f
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val fold = 16f
            val r = 8f

            val bodyPath = Path().apply {
                moveTo(r, 0f); lineTo(w - fold, 0f)
                lineTo(w, fold); lineTo(w, h - r)
                quadTo(w, h, w - r, h)
                lineTo(r, h); quadTo(0f, h, 0f, h - r)
                lineTo(0f, r); quadTo(0f, 0f, r, 0f)
                close()
            }
            canvas.drawPath(bodyPath, bodyPaint)
            val foldPath = Path().apply {
                moveTo(w - fold, 0f); lineTo(w, fold)
                lineTo(w - fold, fold); close()
            }
            canvas.drawPath(foldPath, foldPaint)
            canvas.drawPath(bodyPath, borderPaint)

            // İçeride çizim varsa küçük çizgiler, yoksa + işareti
            if (!miniCanvas.isEmpty()) {
                canvas.drawLine(14f, h * 0.32f, w - 14f, h * 0.32f, linePaint)
                canvas.drawLine(14f, h * 0.52f, w * 0.72f, h * 0.52f, linePaint)
                canvas.drawLine(14f, h * 0.70f, w * 0.52f, h * 0.70f, linePaint)
            } else {
                canvas.drawText("+", w / 2f, h * 0.64f, plusPaint)
            }
        }
    }

    // ==========================================
    // GENİŞLETİLMİŞ GÖRÜNÜM
    // ==========================================
    private val expandedView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor("#FFFDE7"))
        elevation = 32f
        visibility = GONE
    }

    // Üst bar — başlık + butonlar
    private val topBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(Color.parseColor("#FFD600"))
        setPadding(24, 16, 16, 16)
        gravity = Gravity.CENTER_VERTICAL
    }

    private val titleLabel = TextView(context).apply {
        text = "📝 Not"
        textSize = 15f
        setTextColor(Color.parseColor("#5D4037"))
        typeface = Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    // Geri al butonu
    private val btnUndo = TextView(context).apply {
        text = "↩"
        textSize = 20f
        setTextColor(Color.parseColor("#5D4037"))
        setPadding(16, 0, 16, 0)
    }

    // Temizle butonu
    private val btnClear = TextView(context).apply {
        text = "🗑"
        textSize = 18f
        setTextColor(Color.parseColor("#5D4037"))
        setPadding(12, 0, 12, 0)
    }

    // Kaydet (✓)
    private val btnSave = TextView(context).apply {
        text = "✓"
        textSize = 24f
        setTextColor(Color.parseColor("#2E7D32"))
        typeface = Typeface.DEFAULT_BOLD
        setPadding(16, 0, 16, 0)
    }

    // Çıkış/Sil (✕)
    private val btnClose = TextView(context).apply {
        text = "✕"
        textSize = 24f
        setTextColor(Color.parseColor("#C62828"))
        typeface = Typeface.DEFAULT_BOLD
        setPadding(16, 0, 8, 0)
    }

    // Alt bar — boyut tutacağı
    private val bottomBar = FrameLayout(context).apply {
        setBackgroundColor(Color.parseColor("#FFF9C4"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 40
        )
    }

    private val resizeHandle = View(context).apply {
        layoutParams = FrameLayout.LayoutParams(48, 40, Gravity.END)
        background = object : android.graphics.drawable.Drawable() {
            val p = Paint().apply {
                color = Color.parseColor("#BDBDBD")
                style = Paint.Style.STROKE
                strokeWidth = 3.5f
                isAntiAlias = true
                strokeCap = Paint.Cap.ROUND
            }
            override fun draw(c: Canvas) {
                val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
                c.drawLine(w * 0.4f, h * 0.9f, w * 0.9f, h * 0.4f, p)
                c.drawLine(w * 0.65f, h * 0.9f, w * 0.9f, h * 0.65f, p)
            }
            override fun setAlpha(a: Int) {}
            override fun setColorFilter(cf: ColorFilter?) {}
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity() = PixelFormat.TRANSPARENT
        }
    }

    // Boyut değiştirme değişkenleri
    private var resizeStartX = 0f
    private var resizeStartY = 0f
    private var resizeStartW = 0
    private var resizeStartH = 0

    // ==========================================
    // INIT
    // ==========================================
    init {
        // Pin boyutu 72x72
        pinView.layoutParams = LayoutParams(72, 72)
        addView(pinView)

        // Expanded view yapısı
        topBar.addView(titleLabel)
        topBar.addView(btnUndo)
        topBar.addView(btnClear)
        topBar.addView(btnSave)
        topBar.addView(btnClose)

        miniCanvas.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        )

        bottomBar.addView(resizeHandle)

        expandedView.addView(topBar)
        expandedView.addView(miniCanvas)
        expandedView.addView(bottomBar)

        expandedView.layoutParams = LayoutParams(noteWidth, noteHeight)
        addView(expandedView)

        setupListeners()
        updatePinLayout()
    }

    // ==========================================
    // LISTENER'LAR
    // ==========================================
    private fun setupListeners() {

        // Pin'e dokunma — sürükle veya aç
        var pinDownRawX = 0f
        var pinDownRawY = 0f
        var pinMoved = false

        pinView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // View'ın parent içindeki gerçek konumunu al
                    val loc = IntArray(2)
                    v.getLocationInWindow(loc)
                    val parentLoc = IntArray(2)
                    (parent as? android.view.View)?.getLocationInWindow(parentLoc)
                        ?: run { return@setOnTouchListener true }

                    // Parmak ile pin'in sol üst köşesi arasındaki offset
                    pinDownRawX = event.rawX - (loc[0] - parentLoc[0]).toFloat()
                    pinDownRawY = event.rawY - (loc[1] - parentLoc[1]).toFloat()
                    pinMoved = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val nx = event.rawX - pinDownRawX
                    val ny = event.rawY - pinDownRawY
                    if (Math.abs(nx - pinX) > 10f || Math.abs(ny - pinY) > 10f) {
                        pinMoved = true
                    }
                    pinX = nx
                    pinY = ny
                    updatePinLayout()
                }
                MotionEvent.ACTION_UP -> {
                    if (!pinMoved) expand()
                }
            }
            true
        }

        // ↩ Geri al
        btnUndo.setOnClickListener { miniCanvas.undo() }

        // 🗑 Temizle
        btnClear.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("Notu Temizle")
                .setMessage("Tüm çizimler silinsin mi?")
                .setPositiveButton("Temizle") { _, _ -> miniCanvas.clear() }
                .setNegativeButton("İptal", null)
                .show()
        }

        // ✓ Kaydet ve kapat
        btnSave.setOnClickListener { collapse() }

        // ✕ Çık mı Sil mi?
        btnClose.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("Ne yapmak istiyorsunuz?")
                .setItems(arrayOf("↩️ Kaydetmeden Çık", "🗑️ Sticky Notu Tamamen Sil")) { _, which ->
                    when (which) {
                        0 -> collapse() // Not içeriği pin'de korunur
                        1 -> onDeleteRequest?.invoke() // Tamamen sil
                    }
                }
                .show()
        }

        // Köşeden boyut değiştir
        resizeHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeStartX = event.rawX
                    resizeStartY = event.rawY
                    resizeStartW = noteWidth
                    resizeStartH = noteHeight
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    noteWidth = (resizeStartW + (event.rawX - resizeStartX).toInt()).coerceIn(400, 1400)
                    noteHeight = (resizeStartH + (event.rawY - resizeStartY).toInt()).coerceIn(300, 1000)
                    expandedView.layoutParams = LayoutParams(noteWidth, noteHeight)
                    expandedView.requestLayout()
                }
            }
            true
        }
    }

    // ==========================================
    // AÇMA / KAPAMA
    // ==========================================
    private fun expand() {
        isExpanded = true
        pinView.visibility = GONE
        expandedView.visibility = VISIBLE
        // Margin 0 — StickyNoteView zaten pinX/pinY'de duruyor
        // Ekstra margin eklemek çift koordinata yol açıyor
        expandedView.layoutParams = LayoutParams(noteWidth, noteHeight)
        expandedView.requestLayout()
    }

    private fun collapse() {
        isExpanded = false
        expandedView.visibility = GONE
        pinView.visibility = VISIBLE
        pinView.invalidate()
        updatePinLayout()
    }

    private fun updatePinLayout() {
        val lp = (layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        lp.leftMargin = pinX.toInt()
        lp.topMargin = pinY.toInt()
        layoutParams = lp
    }
}