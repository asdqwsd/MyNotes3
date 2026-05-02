package com.example.mynotes

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

data class Stroke(val path: Path, val paint: Paint)

class DrawView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    // ==========================================
    // 1. KAĞIT VE MASA BOYUTLARI MOTORU
    // ==========================================
    private var paperWidth = 1080f
    private var paperHeight = 1527f

    private val paperBorderPaint = Paint().apply {
        color = Color.parseColor("#B0B0B0")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val paperPaint = Paint().apply { color = Color.WHITE }

    // --- ZOOM VE PAN (KAYDIRMA) MOTORU ---
    private val mMatrix = Matrix()
    private val mInverseMatrix = Matrix()
    private var isMultiTouch = false

    // Aktif stylus çizimi sırasında parmak dokunuşlarını reddet
    private var isStylusActive = false
    // Tek parmak pan için
    private var fingerPanStartX = 0f
    private var fingerPanStartY = 0f
    private var mScaleFactor = 1.0f
    private var lastPanX = 0f
    private var lastPanY = 0f
    var isZoomLocked = false
    var onZoomChanged: ((Int) -> Unit)? = null
    fun getCurrentScale() = mScaleFactor
    private var minScale = 1.0f

    // --- KUSURSUZ YAKINLAŞTIRMA MOTORU ---
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (isZoomLocked) return true
            var scaleMultiplier = detector.scaleFactor
            val oldScale = mScaleFactor
            mScaleFactor *= scaleMultiplier
            mScaleFactor = Math.max(0.05f, Math.min(mScaleFactor, 50.0f))
            scaleMultiplier = mScaleFactor / oldScale

            mMatrix.postScale(scaleMultiplier, scaleMultiplier, detector.focusX, detector.focusY)
            checkBounds()
            mMatrix.invert(mInverseMatrix)
            onZoomChanged?.invoke((mScaleFactor * 100).toInt())
            invalidate()
            return true
        }
    })

    // --- ARKA PLAN ---
    enum class BgType { PLAIN, LINED_SMALL, LINED_MEDIUM, LINED_LARGE, SQUARED_SMALL, SQUARED_MEDIUM, SQUARED_LARGE }
    private var currentBgType = BgType.PLAIN
    private var currentBgColor = Color.TRANSPARENT
    private val gridPaint = Paint().apply { color = Color.parseColor("#E0E0E0"); strokeWidth = 3f }

    // --- ÇİZİM DEĞİŞKENLERİ ---
    private var drawPath = Path()
    private var drawPaint = Paint()
    private lateinit var canvasBitmap: Bitmap
    private lateinit var drawCanvas: Canvas
    private var canvasPaint = Paint(Paint.DITHER_FLAG)
    private var paintColor = Color.BLACK
    private var isEraser = false
    // PDF sayfası arka plan — silgi bunu etkilemez, çizim katmanının altında durur
    private var pdfBackgroundBitmap: Bitmap? = null
    private var backgroundBitmap: Bitmap? = null
    // MainActivity okuyabilsin — fosforlu/kalem kontrolü için
    var currentTool = 0
    // Silgiye geçmeden önce hangi araç kullanılıyordu — MainActivity okuyabilsin
    var lastToolBeforeEraser = 0
    // Silgi hareketinin tamamını biriktirir — undo için tam path kaydedilir
    private val eraserStrokePath = Path()
    private var penSize = 5f
    private var highlighterSize = 15f
    private var eraserSize = 20f

    var onToolSizeChanged: ((Int) -> Unit)? = null
    var onEraserFinished: (() -> Unit)? = null

    private val undoStack = mutableListOf<Stroke>()
    private val redoStack = mutableListOf<Stroke>()
    private var cursorPaint = Paint()
    private var nodePaint = Paint()

    private var currentX = 0f
    private var currentY = 0f
    private var isTouching = false

    // --- TAŞIMA (MOVE) VE KEMENT DEĞİŞKENLERİ ---
    private var isLassoMode = false
    private var lassoBitmap: Bitmap? = null
    private var lassoRect = RectF()
    private var isMovingLasso = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    // Seçilen stroke'ların listesi — taşıma sırasında kullanılır
    private val selectedStrokes = mutableListOf<Stroke>()
    private var lassoOffsetX = 0f
    private var lassoOffsetY = 0f
    // Kement döndürme değişkenleri
    private var isRotatingLasso = false
    private var lassoRotation = 0f
    private var lassoRotateStartAngle = 0f
    private var lassoCenterX = 0f
    private var lassoCenterY = 0f
    private val lassoPath = Path()
    private val lassoPaint = Paint().apply {
        color = Color.BLUE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }

    // --- AKILLI ŞEKİL VE NODE DEĞİŞKENLERİ ---
    private val shapeHandler = Handler(Looper.getMainLooper())
    private var isShapeSnapped = false
    private var startDrawX = 0f
    private var startDrawY = 0f
    private val HOLD_DELAY = 1200L
    private val TOUCH_TOLERANCE = 5f
    private var lastMoveX = 0f
    private var lastMoveY = 0f

    // POLYLINE = L, Z, köşeli U gibi kapalı olmayan çok segmentli şekiller
    private enum class ShapeType { NONE, LINE, POLYLINE, CIRCLE, RECTANGLE, TRIANGLE }
    private var detectedShape = ShapeType.NONE
    private var shapeCenterX = 0f
    private var shapeCenterY = 0f
    private val pathPoints = mutableListOf<PointF>()
    private var origShapeWidth = 0f
    private var origShapeHeight = 0f
    private var initialSnapRadius = 0f
    private var shapeAngle = 0f
    private val shapeRunnable = Runnable { snapToShape() }

    // Şekil Düzenleme (Node) Değişkenleri
    private var isEditingShape = false
    private val activeNodes = mutableListOf<PointF>()
    private var draggingNodeIndex = -1

    init {
        setupDrawing()
    }

    private fun setupDrawing() {
        // Çizimi GPU'ya devret — tabletlerde 60FPS için zorunlu
        setLayerType(LAYER_TYPE_HARDWARE, null)

        drawPaint.color = paintColor
        drawPaint.isAntiAlias = true
        drawPaint.style = Paint.Style.STROKE
        drawPaint.strokeJoin = Paint.Join.ROUND
        drawPaint.strokeCap = Paint.Cap.ROUND
        drawPaint.strokeWidth = penSize

        cursorPaint.color = Color.GRAY
        cursorPaint.isAntiAlias = true
        cursorPaint.style = Paint.Style.STROKE
        cursorPaint.strokeWidth = 3f

        nodePaint.color = Color.parseColor("#2196F3")
        nodePaint.isAntiAlias = true
        nodePaint.style = Paint.Style.FILL
    }

    fun isLassoActive() = isLassoMode
    fun setLassoMode(enabled: Boolean) {
        bakeActiveShape() // Kemente geçerken açıkta şekil varsa kaydet
        isLassoMode = enabled
        if (!enabled) lassoPath.reset()
        invalidate()
    }

    fun setPaperSize(sizeName: String) {
        when (sizeName) {
            "A3" -> { paperWidth = 1527f; paperHeight = 2160f }
            "A4" -> { paperWidth = 1080f; paperHeight = 1527f }
            "A5" -> { paperWidth = 764f; paperHeight = 1080f }
        }
        initPaper()
        invalidate()
    }

    private fun initPaper() {
        val newBitmap = Bitmap.createBitmap(paperWidth.toInt(), paperHeight.toInt(), Bitmap.Config.ARGB_8888)
        val newCanvas = Canvas(newBitmap)
        if (this::canvasBitmap.isInitialized) {
            newCanvas.drawBitmap(canvasBitmap, 0f, 0f, null)
            val oldBitmap = canvasBitmap
            canvasBitmap = newBitmap
            drawCanvas = newCanvas
            oldBitmap.recycle()
        } else {
            canvasBitmap = newBitmap
            drawCanvas = newCanvas
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        val widthRatio = w.toFloat() / paperWidth
        val heightRatio = h.toFloat() / paperHeight
        minScale = Math.min(widthRatio, heightRatio)

        if (!this::canvasBitmap.isInitialized) {
            initPaper()
            mScaleFactor = minScale
            mMatrix.reset()
            mMatrix.postScale(mScaleFactor, mScaleFactor)
            mMatrix.postTranslate((w - (paperWidth * mScaleFactor)) / 2f, (h - (paperHeight * mScaleFactor)) / 2f)
            mMatrix.invert(mInverseMatrix)
        } else {
            if (mScaleFactor < minScale) mScaleFactor = minScale
            val values = FloatArray(9)
            mMatrix.getValues(values)
            values[Matrix.MSCALE_X] = mScaleFactor
            values[Matrix.MSCALE_Y] = mScaleFactor
            mMatrix.setValues(values)
            checkBounds()
            mMatrix.invert(mInverseMatrix)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.parseColor("#E5E5E5"))
        canvas.save()
        canvas.concat(mMatrix)

        val paperRect = RectF(0f, 0f, paperWidth, paperHeight)
        canvas.drawRect(paperRect, paperPaint.apply { color = if (currentBgColor == Color.TRANSPARENT) Color.WHITE else currentBgColor })
        canvas.drawRect(paperRect, paperBorderPaint)
        canvas.save()
        canvas.clipRect(paperRect)

        if (this::canvasBitmap.isInitialized) {
            val spacing = when (currentBgType) {
                BgType.LINED_SMALL, BgType.SQUARED_SMALL -> 60f
                BgType.LINED_MEDIUM, BgType.SQUARED_MEDIUM -> 100f
                BgType.LINED_LARGE, BgType.SQUARED_LARGE -> 160f
                else -> 100f
            }
            if (currentBgType.name.startsWith("LINED")) {
                var y = spacing
                while (y < paperHeight) { canvas.drawLine(0f, y, paperWidth, y, gridPaint); y += spacing }
            } else if (currentBgType.name.startsWith("SQUARED")) {
                var y = spacing
                while (y < paperHeight) { canvas.drawLine(0f, y, paperWidth, y, gridPaint); y += spacing }
                var x = spacing
                while (x < paperWidth) { canvas.drawLine(x, 0f, x, paperHeight, gridPaint); x += spacing }
            }
            // PDF arka planı varsa çizim katmanının altına çiz
            pdfBackgroundBitmap?.let { canvas.drawBitmap(it, 0f, 0f, canvasPaint) }
            canvas.drawBitmap(canvasBitmap, 0f, 0f, canvasPaint)
        }

        // KEMENT ÇİZİMİ
        if (isLassoMode) {
            // Kement çiziliyorken path'i göster
            if (!isMovingLasso) {
                canvas.drawPath(lassoPath, lassoPaint)
            }

            // Seçili stroke'ları offset + rotasyon ile göster
            if (selectedStrokes.isNotEmpty()) {
                val selectionBorderPaint = Paint().apply {
                    color = Color.parseColor("#2196F3")
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                    pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
                    isAntiAlias = true
                }
                val handleFillPaint = Paint().apply {
                    color = Color.WHITE
                    style = Paint.Style.FILL
                    isAntiAlias = true
                }
                val handleBorderPaint = Paint().apply {
                    color = Color.parseColor("#2196F3")
                    style = Paint.Style.STROKE
                    strokeWidth = 4f
                    isAntiAlias = true
                }

                // Stroke'ları döndürülmüş şekilde çiz
                for (stroke in selectedStrokes) {
                    val transformedPath = Path(stroke.path)
                    val m = Matrix()
                    m.setTranslate(lassoOffsetX, lassoOffsetY)
                    m.postRotate(lassoRotation, lassoCenterX, lassoCenterY)
                    transformedPath.transform(m)
                    canvas.drawPath(transformedPath, stroke.paint)
                }

                // Seçim çerçevesi — döndürülmüş
                canvas.save()
                canvas.rotate(lassoRotation, lassoCenterX, lassoCenterY)
                canvas.drawRect(lassoRect, selectionBorderPaint)

                // Döndürme kolu — sağ üst köşede mavi daire
                val handleX = lassoRect.right
                val handleY = lassoRect.top
                canvas.drawCircle(handleX, handleY, 28f, handleFillPaint)
                canvas.drawCircle(handleX, handleY, 28f, handleBorderPaint)

                // Döndürme ikonu (↻)
                val iconPaint = Paint().apply {
                    color = Color.parseColor("#2196F3")
                    style = Paint.Style.STROKE
                    strokeWidth = 4f
                    isAntiAlias = true
                    strokeCap = Paint.Cap.ROUND
                }
                val iconRect = RectF(handleX - 12f, handleY - 12f, handleX + 12f, handleY + 12f)
                canvas.drawArc(iconRect, -200f, 260f, false, iconPaint)
                canvas.restore()
            }
        }

        // NORMAL ÇİZİM VE ŞEKİL (NODE) ÇİZİMİ
        if (isEditingShape) {
            canvas.drawPath(drawPath, drawPaint)
            for (node in activeNodes) {
                canvas.drawCircle(node.x, node.y, 25f, nodePaint)
            }
        } else if (!isEraser && !isLassoMode) {
            canvas.drawPath(drawPath, drawPaint)
        }

        // Silgi imleci: içi yarı saydam beyaz + dışı koyu kenarlık
        if (isEraser && isTouching) {
            val eraserRadius = eraserSize / 2f

            // İç dolgu — neyi sileceğini gösterir
            val eraserFillPaint = Paint().apply {
                color = Color.argb(60, 255, 255, 255)
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            // Dış kenarlık — koyu, her kağıt renginde görünür
            val eraserBorderPaint = Paint().apply {
                color = Color.parseColor("#333333")
                style = Paint.Style.STROKE
                strokeWidth = 3f
                isAntiAlias = true
            }
            canvas.drawCircle(currentX, currentY, eraserRadius, eraserFillPaint)
            canvas.drawCircle(currentX, currentY, eraserRadius, eraserBorderPaint)
        }
        canvas.restore()
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val toolType = event.getToolType(0)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS ||
                toolType == MotionEvent.TOOL_TYPE_ERASER
        val isFinger = toolType == MotionEvent.TOOL_TYPE_FINGER ||
                toolType == MotionEvent.TOOL_TYPE_UNKNOWN

        // AVUÇ İÇİ REDDİ — büyük temas alanı = avuç, reddet
        if (isFinger && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val touchMajor = event.touchMajor
            if (touchMajor > 120f) return true
        }

        // Stylus silgi ucunu otomatik algıla
        if (toolType == MotionEvent.TOOL_TYPE_ERASER) {
            if (!isEraser) {
                if (currentTool != 2) lastToolBeforeEraser = currentTool
                setEraser(true)
            }
        }

        // ÇOK PARMAK → her zaman zoom/pan (stylus olsa bile)
        if (event.pointerCount > 1) {
            isStylusActive = false
            scaleDetector.onTouchEvent(event)
            isMultiTouch = true
            val currentPanX = (event.getX(0) + event.getX(1)) / 2f
            val currentPanY = (event.getY(0) + event.getY(1)) / 2f
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    lastPanX = currentPanX
                    lastPanY = currentPanY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isZoomLocked) {
                        mMatrix.postTranslate(currentPanX - lastPanX, currentPanY - lastPanY)
                        checkBounds()
                        mMatrix.invert(mInverseMatrix)
                        invalidate()
                    }
                    lastPanX = currentPanX
                    lastPanY = currentPanY
                }
            }
            return true
        }

        // Çok dokunuş sonrası tek dokunuşa geçiş
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (isMultiTouch) {
                isMultiTouch = false
                isStylusActive = false
                return true
            }
        }
        if (isMultiTouch) return true

        // TEK PARMAK → PAN (zoom kilitli değilse)
        if (isFinger && !isStylus) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fingerPanStartX = event.x
                    fingerPanStartY = event.y
                    lastPanX = event.x
                    lastPanY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isZoomLocked) {
                        val dx = event.x - lastPanX
                        val dy = event.y - lastPanY
                        mMatrix.postTranslate(dx, dy)
                        checkBounds()
                        mMatrix.invert(mInverseMatrix)
                        onZoomChanged?.invoke((mScaleFactor * 100).toInt())
                        invalidate()
                    }
                    lastPanX = event.x
                    lastPanY = event.y
                }
                MotionEvent.ACTION_UP -> { }
            }
            return true
        }

        // STYLUS → ÇİZİM
        if (event.actionMasked == MotionEvent.ACTION_DOWN) isStylusActive = true
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) isStylusActive = false

        val point = floatArrayOf(event.x, event.y)
        mInverseMatrix.mapPoints(point)
        currentX = point[0]
        currentY = point[1]

        if (isLassoMode) {
            handleLassoTouch(event.action, currentX, currentY)
        } else {
            handleDrawingTouch(event.action, currentX, currentY)
        }
        invalidate()
        return true
    }

    // --- KEMENT (LASSO) MOTORU ---
    private fun handleLassoTouch(action: Int, x: Float, y: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (selectedStrokes.isNotEmpty()) {
                    // Döndürme kolu kontrolü — seçim kutusunun sağ üst köşesi
                    val handleX = lassoRect.right
                    val handleY = lassoRect.top
                    val distToHandle = Math.hypot(
                        (x - handleX).toDouble(), (y - handleY).toDouble()
                    ).toFloat()

                    if (distToHandle < 60f) {
                        // Döndürme koluna dokunuldu
                        isRotatingLasso = true
                        isMovingLasso = false
                        lassoCenterX = lassoRect.centerX()
                        lassoCenterY = lassoRect.centerY()
                        lassoRotateStartAngle = Math.toDegrees(
                            Math.atan2((y - lassoCenterY).toDouble(), (x - lassoCenterX).toDouble())
                        ).toFloat()
                    } else if (lassoRect.contains(x, y)) {
                        // Alan içine dokunuldu — taşı
                        isMovingLasso = true
                        isRotatingLasso = false
                    } else {
                        // Dışına dokunuldu — seçili stroke'ları önce canvas'a kaydet
                        if (selectedStrokes.isNotEmpty()) {
                            for (stroke in selectedStrokes) {
                                val transformedPath = Path(stroke.path)
                                val m = Matrix()
                                m.setTranslate(lassoOffsetX, lassoOffsetY)
                                m.postRotate(lassoRotation, lassoCenterX, lassoCenterY)
                                transformedPath.transform(m)
                                undoStack.add(Stroke(transformedPath, stroke.paint))
                            }
                            selectedStrokes.clear()
                            lassoBitmap?.recycle()
                            lassoBitmap = null
                            lassoPath.reset()
                            isMovingLasso = false
                            isRotatingLasso = false
                            lassoOffsetX = 0f
                            lassoOffsetY = 0f
                            lassoRotation = 0f
                            redrawBitmap()
                        } else {
                            // Seçim yoksa yeni kement başlat
                            isMovingLasso = false
                            isRotatingLasso = false
                            selectedStrokes.clear()
                            lassoBitmap?.recycle()
                            lassoBitmap = null
                            lassoPath.reset()
                            lassoRotation = 0f
                            lassoPath.moveTo(x, y)
                        }
                    }
                } else {
                    // Yeni kement çizimi başlat
                    isMovingLasso = false
                    selectedStrokes.clear()
                    lassoBitmap?.recycle()
                    lassoBitmap = null
                    lassoPath.reset()
                    lassoPath.moveTo(x, y)
                }
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_MOVE -> {
                if (isRotatingLasso) {
                    // Merkeze göre açı hesapla
                    val currentAngle = Math.toDegrees(
                        Math.atan2((y - lassoCenterY).toDouble(), (x - lassoCenterX).toDouble())
                    ).toFloat()
                    lassoRotation += currentAngle - lassoRotateStartAngle
                    lassoRotateStartAngle = currentAngle
                } else if (isMovingLasso) {
                    val dx = x - lastTouchX
                    val dy = y - lastTouchY
                    lassoOffsetX += dx
                    lassoOffsetY += dy
                    lassoRect.offset(dx, dy)
                    lassoCenterX = lassoRect.centerX()
                    lassoCenterY = lassoRect.centerY()
                } else {
                    lassoPath.lineTo(x, y)
                }
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_UP -> {
                when {
                    // Döndürme bitti — stroke'ları döndürülmüş halde yapıştır
                    isRotatingLasso -> {
                        isRotatingLasso = false
                        // Döndürme bitti — stroke'ları döndürülmüş halde undoStack'e kaydet
                        for (stroke in selectedStrokes) {
                            val transformedPath = Path(stroke.path)
                            val m = Matrix()
                            m.setTranslate(lassoOffsetX, lassoOffsetY)
                            m.postRotate(lassoRotation, lassoCenterX, lassoCenterY)
                            transformedPath.transform(m)
                            undoStack.add(Stroke(transformedPath, stroke.paint))
                        }
                        selectedStrokes.clear()
                        lassoBitmap?.recycle()
                        lassoBitmap = null
                        lassoPath.reset()
                        lassoOffsetX = 0f
                        lassoOffsetY = 0f
                        lassoRotation = 0f
                        // Canvas'ı yeniden çiz — kalıcı olur
                        redrawBitmap()
                    }

                    // Taşıma bitti — stroke'ları yeni konuma yapıştır
                    isMovingLasso -> {
                        for (stroke in selectedStrokes) {
                            val transformedPath = Path(stroke.path)
                            val m = Matrix()
                            m.setTranslate(lassoOffsetX, lassoOffsetY)
                            m.postRotate(lassoRotation, lassoCenterX, lassoCenterY)
                            transformedPath.transform(m)
                            // drawCanvas'a direkt değil — undoStack'e ekle
                            undoStack.add(Stroke(transformedPath, stroke.paint))
                        }
                        selectedStrokes.clear()
                        lassoBitmap?.recycle()
                        lassoBitmap = null
                        lassoPath.reset()
                        isMovingLasso = false
                        lassoOffsetX = 0f
                        lassoOffsetY = 0f
                        lassoRotation = 0f
                        // undoStack'ten canvas'ı yeniden çiz — kalıcı olur
                        redrawBitmap()
                    }

                    // Yeni kement çizimi tamamlandı — stroke seçimi yap
                    else -> {
                        lassoPath.close()
                        val bounds = RectF()
                        lassoPath.computeBounds(bounds, true)

                        if (!bounds.isEmpty) {
                            lassoRect = bounds
                            lassoOffsetX = 0f
                            lassoOffsetY = 0f
                            lassoRotation = 0f
                            lassoCenterX = bounds.centerX()
                            lassoCenterY = bounds.centerY()

                            val region = android.graphics.Region()
                            val clipRegion = android.graphics.Region(
                                bounds.left.toInt() - 1,
                                bounds.top.toInt() - 1,
                                bounds.right.toInt() + 1,
                                bounds.bottom.toInt() + 1
                            )
                            region.setPath(lassoPath, clipRegion)

                            val toRemove = mutableListOf<Stroke>()
                            for (stroke in undoStack) {
                                if (strokeIntersectsRegion(stroke, region)) {
                                    toRemove.add(stroke)
                                }
                            }

                            if (toRemove.isNotEmpty()) {
                                selectedStrokes.addAll(toRemove)
                                undoStack.removeAll(toRemove)
                                redrawBitmap()
                            } else {
                                lassoPath.reset()
                                selectedStrokes.clear()
                            }
                        }
                    }
                }
            }
        }
    }

    // Stroke'un herhangi bir noktası Region içinde mi kontrol et
    private fun strokeIntersectsRegion(stroke: Stroke, region: android.graphics.Region): Boolean {
        val pm = android.graphics.PathMeasure(stroke.path, false)
        val coords = FloatArray(2)
        val step = 20f // Her 20 pikselde bir kontrol et
        var distance = 0f
        val length = pm.length
        if (length == 0f) return false
        while (distance <= length) {
            pm.getPosTan(distance, coords, null)
            if (region.contains(coords[0].toInt(), coords[1].toInt())) return true
            distance += step
        }
        return false
    }

    // --- NORMAL ÇİZİM VE NODE ŞEKİL MOTORU ---
    private fun handleDrawingTouch(action: Int, x: Float, y: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                // 1. NODE YAKALAMA
                if (isEditingShape && activeNodes.isNotEmpty()) {
                    for (i in activeNodes.indices) {
                        if (Math.hypot((x - activeNodes[i].x).toDouble(), (y - activeNodes[i].y).toDouble()) < 60f) {
                            draggingNodeIndex = i
                            return
                        }
                    }
                    bakeActiveShape() // Node'a dokunulmadıysa şekli mühürle
                }

                // 2. NORMAL ÇİZİM
                isTouching = true
                startDrawX = x
                startDrawY = y
                lastMoveX = x
                lastMoveY = y

                drawPath.reset()
                drawPath.moveTo(x, y)
                pathPoints.clear()
                pathPoints.add(PointF(x, y))

                // Silgi başlayınca birikim path'ini sıfırla
                if (isEraser) {
                    eraserStrokePath.reset()
                    eraserStrokePath.moveTo(x, y)
                }

                shapeHandler.removeCallbacks(shapeRunnable)
                isShapeSnapped = false
                detectedShape = ShapeType.NONE
                shapeHandler.postDelayed(shapeRunnable, HOLD_DELAY)
            }
            MotionEvent.ACTION_MOVE -> {
                // NODE SÜRÜKLEME
                if (draggingNodeIndex != -1) {
                    activeNodes[draggingNodeIndex].x = x
                    activeNodes[draggingNodeIndex].y = y
                    updatePathFromNodes()
                    return
                }

                // SİLGİ MODU: Her harekette anında canvas'a uygula + tam path'i biriktir
                if (isEraser) {
                    drawPath.lineTo(x, y)
                    eraserStrokePath.lineTo(x, y)
                    drawCanvas.drawPath(drawPath, drawPaint)
                    drawPath.reset()
                    drawPath.moveTo(x, y)
                    return
                }

                if (!isShapeSnapped) {
                    drawPath.lineTo(x, y)
                    pathPoints.add(PointF(x, y))

                    if (abs(x - lastMoveX) >= TOUCH_TOLERANCE || abs(y - lastMoveY) >= TOUCH_TOLERANCE) {
                        shapeHandler.removeCallbacks(shapeRunnable)
                        shapeHandler.postDelayed(shapeRunnable, HOLD_DELAY)
                        lastMoveX = x
                        lastMoveY = y
                    }
                } else {
                    updateLiveShape(x, y)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (draggingNodeIndex != -1) {
                    draggingNodeIndex = -1
                    return
                }

                isTouching = false
                shapeHandler.removeCallbacks(shapeRunnable)

                if (!isShapeSnapped) {
                    drawPath.lineTo(x, y)
                    drawCanvas.drawPath(drawPath, drawPaint)
                    saveStrokeToHistory(drawPath)
                    drawPath.reset()
                    pathPoints.clear()
                } else {
                    isEditingShape = true
                }

                // Silgi kullanımı bitti — tam stroke'u history'e kaydet, sonra araca dön
                if (isEraser) {
                    eraserStrokePath.lineTo(x, y)
                    saveStrokeToHistory(eraserStrokePath) // Tam silgi yolu kaydedildi
                    if (lastToolBeforeEraser == 1) setHighlighter() else setNormalPen()
                    onEraserFinished?.invoke()
                }
            }
        }
    }

    private fun cropLassoArea(bounds: RectF): Bitmap? {
        try {
            val left = bounds.left.toInt().coerceAtLeast(0)
            val top = bounds.top.toInt().coerceAtLeast(0)
            var width = bounds.width().toInt()
            var height = bounds.height().toInt()
            if (left + width > canvasBitmap.width) width = canvasBitmap.width - left
            if (top + height > canvasBitmap.height) height = canvasBitmap.height - top
            if (width <= 0 || height <= 0) return null

            // 1. Lasso path'ini bounding box koordinatına taşı
            val offsetPath = Path(lassoPath)
            val pathMatrix = Matrix()
            pathMatrix.setTranslate(-left.toFloat(), -top.toFloat())
            offsetPath.transform(pathMatrix)

            // 2. Boş şeffaf bitmap oluştur
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val resultCanvas = Canvas(result)

            // 3. Lasso path'i mask olarak uygula — sadece içi görünür
            resultCanvas.clipPath(offsetPath)

            // 4. Orijinal canvas'tan sadece seçili alanı çiz
            resultCanvas.drawBitmap(canvasBitmap, -left.toFloat(), -top.toFloat(), null)

            return result
        } catch (e: Exception) { return null }
    }

    private fun checkBounds() {
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth == 0f || viewHeight == 0f) return

        val values = FloatArray(9)
        mMatrix.getValues(values)
        val transX = values[Matrix.MTRANS_X]
        val transY = values[Matrix.MTRANS_Y]
        val scaleX = values[Matrix.MSCALE_X]
        val scaleY = values[Matrix.MSCALE_Y]

        val currentWidth = paperWidth * scaleX
        val currentHeight = paperHeight * scaleY

        var newTransX = transX
        var newTransY = transY
        val horizontalPadding = 150f
        val verticalPadding = viewHeight / 2f

        if (currentWidth <= viewWidth) newTransX = (viewWidth - currentWidth) / 2f
        else newTransX = Math.max(viewWidth - currentWidth - horizontalPadding, Math.min(horizontalPadding, transX))

        if (currentHeight <= viewHeight) newTransY = (viewHeight - currentHeight) / 2f
        else newTransY = Math.max(viewHeight - currentHeight - verticalPadding, Math.min(verticalPadding, transY))

        if (newTransX != transX || newTransY != transY) {
            values[Matrix.MTRANS_X] = newTransX
            values[Matrix.MTRANS_Y] = newTransY
            mMatrix.setValues(values)
        }
    }

    private fun redrawBitmap() {
        // Canvas'ı tamamen sıfırla
        drawCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        // Sadece undoStack'teki stroke'ları replay et — backgroundBitmap yok
        for (stroke in undoStack) drawCanvas.drawPath(stroke.path, stroke.paint)
        invalidate()
    }

    fun undo() { if (undoStack.isNotEmpty()) { redoStack.add(undoStack.removeAt(undoStack.size - 1)); redrawBitmap() } }
    fun redo() { if (redoStack.isNotEmpty()) { undoStack.add(redoStack.removeAt(redoStack.size - 1)); redrawBitmap() } }

    // Stroke'u tarihe kaydet — redrawBitmap() ÇAĞIRMA (stroke zaten canvas'a çizildi)
    // redrawBitmap() sadece undo/redo için gerekli, her çizimde çağırmak yavaşlatır
    private fun saveStrokeToHistory(path: Path) {
        undoStack.add(Stroke(Path(path), Paint(drawPaint)))
        redoStack.clear()
    }

    // --- YAPAY ZEKA ŞEKİL ALGILAMA MOTORU (AÇI VE YÖN KUSURSUZ) ---
    private fun snapToShape() {
        if (pathPoints.size < 10) return
        val bounds = RectF()
        drawPath.computeBounds(bounds, true)
        val cx = bounds.centerX()
        val cy = bounds.centerY()

        var pathLength = 0f
        for (i in 1 until pathPoints.size) {
            pathLength += Math.hypot((pathPoints[i].x - pathPoints[i - 1].x).toDouble(), (pathPoints[i].y - pathPoints[i - 1].y).toDouble()).toFloat()
        }
        val distanceStartToEnd = Math.hypot((currentX - startDrawX).toDouble(), (currentY - startDrawY).toDouble()).toFloat()
        val isClosed = distanceStartToEnd < (pathLength * 0.25f) || distanceStartToEnd < 150f

        if (!isClosed) {
            // Kapalı değil — köşe var mı diye bak
            val corners = detectCorners(pathPoints)
            if (corners.isNotEmpty()) {
                // L, Z gibi köşeli açık şekil
                detectedShape = ShapeType.POLYLINE
                activeNodes.clear()
                activeNodes.add(PointF(startDrawX, startDrawY)) // Başlangıç noktası
                activeNodes.addAll(corners)                      // Köşe noktaları
                activeNodes.add(PointF(currentX, currentY))      // Bitiş noktası
            } else {
                // Köşe yok — düz çizgi
                detectedShape = ShapeType.LINE
            }
        } else {
            var polygonArea = 0f
            val n = pathPoints.size
            for (i in 0 until n) polygonArea += pathPoints[i].x * pathPoints[(i + 1) % n].y - pathPoints[(i + 1) % n].x * pathPoints[i].y
            polygonArea = abs(polygonArea) / 2f

            val circularity = (4 * Math.PI * polygonArea) / (pathLength * pathLength)

            // YENİ NESİL KUTU ALGORİTMASI: 180 Derecelik tam tarama ile kusursuz açı tespiti
            var minBoundingBoxArea = Float.MAX_VALUE
            var bestAngle = 0f
            var bestOrigWidth = 0f
            var bestOrigHeight = 0f

            for (angle in 0 until 180 step 1) {
                val rad = Math.toRadians(angle.toDouble())
                val s = sin(rad).toFloat()
                val c = cos(rad).toFloat()

                var minX = Float.MAX_VALUE; var maxX = Float.MIN_VALUE
                var minY = Float.MAX_VALUE; var maxY = Float.MIN_VALUE

                for (p in pathPoints) {
                    val px = (p.x - cx) * c + (p.y - cy) * s
                    val py = -(p.x - cx) * s + (p.y - cy) * c
                    if (px < minX) minX = px; if (px > maxX) maxX = px
                    if (py < minY) minY = py; if (py > maxY) maxY = py
                }

                val w = maxX - minX
                val h = maxY - minY
                val area = w * h

                if (area < minBoundingBoxArea) {
                    minBoundingBoxArea = area
                    bestAngle = angle.toFloat()
                    bestOrigWidth = w
                    bestOrigHeight = h
                }
            }

            val fillRatio = if (minBoundingBoxArea > 0) polygonArea / minBoundingBoxArea else 0f

            // Karar Mekanizması
            if (circularity > 0.80) detectedShape = ShapeType.CIRCLE
            else if (fillRatio > 0.70f) detectedShape = ShapeType.RECTANGLE
            else detectedShape = ShapeType.TRIANGLE

            // TERS / YANLIŞ YÖNLÜ ÜÇGENLERİ DÜZELTME (Ağırlık Merkezi Hesaplaması)
            if (detectedShape == ShapeType.TRIANGLE) {
                var sumX = 0f
                var sumY = 0f
                for (p in pathPoints) { sumX += p.x; sumY += p.y }
                val comX = sumX / pathPoints.size
                val comY = sumY / pathPoints.size

                val rad = Math.toRadians(bestAngle.toDouble())
                val s = sin(rad).toFloat()
                val c = cos(rad).toFloat()
                val unrotatedComX = (comX - cx) * c + (comY - cy) * s
                val unrotatedComY = -(comX - cx) * s + (comY - cy) * c

                // Üçgenin tabanı nerede ağırlık yapıyorsa, açıyı oraya göre döndür
                if (abs(unrotatedComX) > abs(unrotatedComY)) {
                    if (unrotatedComX > 0) bestAngle -= 90f // Sağa bakıyorsa sola yatır
                    else bestAngle += 90f // Sola bakıyorsa sağa yatır

                    // Ekseni çevirdiğimiz için genişlik ve yüksekliği yer değiştir
                    val temp = bestOrigWidth
                    bestOrigWidth = bestOrigHeight
                    bestOrigHeight = temp
                } else {
                    if (unrotatedComY < 0) bestAngle += 180f // Aşağı bakıyorsa ters çevir
                }
            }

            origShapeWidth = bestOrigWidth
            origShapeHeight = bestOrigHeight
            shapeAngle = bestAngle
            shapeCenterX = cx
            shapeCenterY = cy
            initialSnapRadius = Math.max(1f, Math.hypot((currentX - cx).toDouble(), (currentY - cy).toDouble()).toFloat())
        }

        isShapeSnapped = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        updateLiveShape(currentX, currentY)
    }

    private fun updateLiveShape(x: Float, y: Float) {
        // POLYLINE için nodlar snap anında ayarlandı, temizleme ve değiştirme
        if (detectedShape == ShapeType.POLYLINE) {
            updatePathFromNodes()
            return
        }
        activeNodes.clear()
        when (detectedShape) {
            ShapeType.LINE -> {
                activeNodes.add(PointF(startDrawX, startDrawY))
                activeNodes.add(PointF(x, y))
            }
            ShapeType.CIRCLE -> {
                val r = Math.hypot((x - shapeCenterX).toDouble(), (y - shapeCenterY).toDouble()).toFloat()
                activeNodes.add(PointF(shapeCenterX, shapeCenterY))
                activeNodes.add(PointF(shapeCenterX + r, shapeCenterY))
            }
            ShapeType.RECTANGLE, ShapeType.TRIANGLE -> {
                val scale = Math.hypot((x - shapeCenterX).toDouble(), (y - shapeCenterY).toDouble()).toFloat() / initialSnapRadius
                val halfW = (origShapeWidth * scale) / 2f
                val halfH = (origShapeHeight * scale) / 2f
                if (detectedShape == ShapeType.RECTANGLE) {
                    activeNodes.add(rotatePoint(shapeCenterX - halfW, shapeCenterY - halfH, shapeCenterX, shapeCenterY, shapeAngle))
                    activeNodes.add(rotatePoint(shapeCenterX + halfW, shapeCenterY - halfH, shapeCenterX, shapeCenterY, shapeAngle))
                    activeNodes.add(rotatePoint(shapeCenterX + halfW, shapeCenterY + halfH, shapeCenterX, shapeCenterY, shapeAngle))
                    activeNodes.add(rotatePoint(shapeCenterX - halfW, shapeCenterY + halfH, shapeCenterX, shapeCenterY, shapeAngle))
                } else {
                    activeNodes.add(rotatePoint(shapeCenterX, shapeCenterY - halfH, shapeCenterX, shapeCenterY, shapeAngle))
                    activeNodes.add(rotatePoint(shapeCenterX + halfW, shapeCenterY + halfH, shapeCenterX, shapeCenterY, shapeAngle))
                    activeNodes.add(rotatePoint(shapeCenterX - halfW, shapeCenterY + halfH, shapeCenterX, shapeCenterY, shapeAngle))
                }
            }
            else -> {}
        }
        updatePathFromNodes()
    }

    private fun updatePathFromNodes() {
        if (activeNodes.isEmpty()) return
        drawPath.reset()
        if (detectedShape == ShapeType.CIRCLE && activeNodes.size == 2) {
            val cx = activeNodes[0].x
            val cy = activeNodes[0].y
            val radius = Math.hypot((activeNodes[1].x - cx).toDouble(), (activeNodes[1].y - cy).toDouble()).toFloat()
            drawPath.addCircle(cx, cy, radius, Path.Direction.CW)
        } else if (detectedShape == ShapeType.LINE) {
            drawPath.moveTo(activeNodes[0].x, activeNodes[0].y)
            drawPath.lineTo(activeNodes[1].x, activeNodes[1].y)
        } else if (detectedShape == ShapeType.POLYLINE) {
            // Kapalı değil — close() YOK, köşeler arasında düz çizgiler
            drawPath.moveTo(activeNodes[0].x, activeNodes[0].y)
            for (i in 1 until activeNodes.size) drawPath.lineTo(activeNodes[i].x, activeNodes[i].y)
        } else {
            drawPath.moveTo(activeNodes[0].x, activeNodes[0].y)
            for (i in 1 until activeNodes.size) drawPath.lineTo(activeNodes[i].x, activeNodes[i].y)
            drawPath.close()
        }
    }

    private fun rotatePoint(px: Float, py: Float, cx: Float, cy: Float, angleDegrees: Float): PointF {
        val angleRad = Math.toRadians(angleDegrees.toDouble())
        val s = sin(angleRad).toFloat(); val c = cos(angleRad).toFloat()
        return PointF((px - cx) * c - (py - cy) * s + cx, (px - cx) * s + (py - cy) * c + cy)
    }

    // Çizilen path içinde köşe (yön değişimi) noktalarını tespit eder
    // Kullanım: L şekli çizince başlangıç-köşe-bitiş üç node üretir
    private fun detectCorners(points: List<PointF>): List<PointF> {
        val corners = mutableListOf<PointF>()
        if (points.size < 20) return corners

        // Pencere boyutu: path uzunluğuna göre otomatik ayarlanır
        val window = maxOf(8, points.size / 15)
        val threshold = 30.0 // Bu açıdan fazla yön değişimi = köşe
        val minGap = maxOf(10, points.size / 6) // İki köşe arası minimum mesafe

        var lastCornerI = 0

        for (i in window until points.size - window) {
            // i noktasından önce gelen yön
            val dx1 = points[i].x - points[i - window].x
            val dy1 = points[i].y - points[i - window].y
            val angle1 = Math.toDegrees(Math.atan2(dy1.toDouble(), dx1.toDouble()))

            // i noktasından sonra gelen yön
            val dx2 = points[i + window].x - points[i].x
            val dy2 = points[i + window].y - points[i].y
            val angle2 = Math.toDegrees(Math.atan2(dy2.toDouble(), dx2.toDouble()))

            var diff = Math.abs(angle2 - angle1)
            if (diff > 180) diff = 360 - diff

            // Yeterince keskin köşe ve bir önceki köşeden yeterince uzaksa kaydet
            if (diff > threshold && (i - lastCornerI) >= minGap) {
                corners.add(points[i])
                lastCornerI = i
            }
        }
        return corners
    }

    private fun bakeActiveShape() {
        if (!isEditingShape) return
        updatePathFromNodes()
        drawCanvas.drawPath(drawPath, drawPaint)
        saveStrokeToHistory(drawPath)

        isEditingShape = false
        isShapeSnapped = false
        activeNodes.clear()
        detectedShape = ShapeType.NONE
        drawPath.reset()
        invalidate()
    }

    // --- DIŞARIYA AÇIK FONKSİYONLAR ---
    fun setNormalPen() { bakeActiveShape(); currentTool = 0; isEraser = false; drawPaint.xfermode = null; drawPaint.alpha = 255; drawPaint.color = paintColor; drawPaint.strokeWidth = penSize; onToolSizeChanged?.invoke(penSize.toInt()) }
    // Fosforlu kalem alfa değeri — dışarıdan ayarlanabilir (varsayılan 70)
    var highlighterAlpha = 70

    fun setHighlighter() {
        bakeActiveShape()
        currentTool = 1
        isEraser = false
        drawPaint.xfermode = null
        drawPaint.color = paintColor
        drawPaint.alpha = highlighterAlpha
        drawPaint.strokeWidth = highlighterSize
        onToolSizeChanged?.invoke(highlighterSize.toInt())
    }

    // Fosforlu parlaklık ve şeffaflığı güncelle — dialog'dan çağrılır
    fun setHighlighterAppearance(alpha: Int, brightnessFloat: Float) {
        highlighterAlpha = alpha

        // Parlaklığı HSV üzerinden uygula
        val hsv = FloatArray(3)
        Color.colorToHSV(paintColor, hsv)
        hsv[2] = brightnessFloat.coerceIn(0.2f, 1.0f)
        paintColor = Color.HSVToColor(hsv)

        if (currentTool == 1) setHighlighter()
    }
    fun setEraser(eraserActive: Boolean) {
        bakeActiveShape()
        if (eraserActive) {
            // Silgiye geçmeden önce mevcut aracı hatırla
            if (currentTool != 2) lastToolBeforeEraser = currentTool
            currentTool = 2
            isEraser = true
            drawPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            drawPaint.alpha = 255
            drawPaint.strokeWidth = eraserSize
            onToolSizeChanged?.invoke(eraserSize.toInt())
        } else {
            setNormalPen()
        }
    }

    // Renk değişince hangi araç aktifse onda kal (fosforluysa fosforlu, kalemse kalem)
    fun setColor(newColor: String) {
        bakeActiveShape()
        paintColor = Color.parseColor(newColor)
        when (currentTool) {
            1 -> setHighlighter() // Fosforluysa fosforlu modda kal
            else -> setNormalPen() // Diğer her durumda normal kalem
        }
    }

    fun clearCanvas() {
        isEditingShape = false; activeNodes.clear(); undoStack.clear(); redoStack.clear()
        backgroundBitmap?.recycle(); backgroundBitmap = null
        if (this::canvasBitmap.isInitialized) canvasBitmap.eraseColor(Color.TRANSPARENT)
        drawPath.reset(); invalidate()
    }

    fun setBrushSize(newSize: Float) { when (currentTool) { 0 -> penSize = newSize; 1 -> highlighterSize = newSize; 2 -> eraserSize = newSize }; drawPaint.strokeWidth = newSize }
    fun setBackgroundStyle(type: BgType, bgColorHex: String, gridColorHex: String = "#E0E0E0") { currentBgType = type; currentBgColor = Color.parseColor(bgColorHex); gridPaint.color = Color.parseColor(gridColorHex); invalidate() }

    fun getBitmapToSave(): Bitmap {
        val saveBitmap = Bitmap.createBitmap(paperWidth.toInt(), paperHeight.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(saveBitmap)
        canvas.drawColor(currentBgColor)

        val spacing = when (currentBgType) {
            BgType.LINED_SMALL, BgType.SQUARED_SMALL -> 60f
            BgType.LINED_MEDIUM, BgType.SQUARED_MEDIUM -> 100f
            BgType.LINED_LARGE, BgType.SQUARED_LARGE -> 160f
            else -> 100f
        }

        if (currentBgType.name.startsWith("LINED")) {
            var y = spacing
            while (y < paperHeight) { canvas.drawLine(0f, y, paperWidth, y, gridPaint); y += spacing }
        } else if (currentBgType.name.startsWith("SQUARED")) {
            var y = spacing
            while (y < paperHeight) { canvas.drawLine(0f, y, paperWidth, y, gridPaint); y += spacing }
            var x = spacing
            while (x < paperWidth) { canvas.drawLine(x, 0f, x, paperHeight, gridPaint); x += spacing }
        }

        // Galeriye kaydederken PDF arka planını da dahil et
        pdfBackgroundBitmap?.let { canvas.drawBitmap(it, 0f, 0f, canvasPaint) }
        canvas.drawBitmap(canvasBitmap, 0f, 0f, canvasPaint)
        return saveBitmap
    }

    fun getDrawingLayer(): Bitmap { return canvasBitmap }

    fun loadDrawingLayer(bitmap: Bitmap) {
        post {
            // Sayfa değişince eski stroke'ları temizle — yeni sayfada görünmesin
            undoStack.clear()
            redoStack.clear()
            isEditingShape = false
            activeNodes.clear()
            drawPath.reset()

            // Yüklenen bitmap'i ölçekle ve canvasBitmap'e direkt çiz
            val scaled = Bitmap.createScaledBitmap(bitmap, paperWidth.toInt(), paperHeight.toInt(), true)
            if (this::canvasBitmap.isInitialized) {
                canvasBitmap.eraseColor(Color.TRANSPARENT)
                drawCanvas.drawBitmap(scaled, 0f, 0f, null)
            }
            if (scaled != bitmap) scaled.recycle()
            invalidate()
        }
    }

    fun loadDrawingToActiveLayer(bitmap: Bitmap) {
        post {
            val scaled = Bitmap.createScaledBitmap(bitmap, paperWidth.toInt(), paperHeight.toInt(), true)
            if (this::canvasBitmap.isInitialized) canvasBitmap.eraseColor(Color.TRANSPARENT)
            drawCanvas.drawBitmap(scaled, 0f, 0f, null)
            if (scaled != bitmap) scaled.recycle()
            invalidate()
        }
    }

    fun insertImage(bitmap: Bitmap) {
        post {
            val ratio = Math.min(paperWidth / bitmap.width, paperHeight / bitmap.height)
            val scaledWidth = (ratio * bitmap.width).toInt()
            val scaledHeight = (ratio * bitmap.height).toInt()
            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)
            drawCanvas.drawBitmap(scaledBitmap, (paperWidth - scaledWidth) / 2f, (paperHeight - scaledHeight) / 2f, null)
            if (scaledBitmap != bitmap) scaledBitmap.recycle()
            invalidate()
        }
    }

    fun applyZoom(targetScale: Float) {
        val scaleRatio = targetScale / mScaleFactor
        mScaleFactor = targetScale
        mMatrix.postScale(scaleRatio, scaleRatio, width / 2f, height / 2f)
        mMatrix.invert(mInverseMatrix)
        onZoomChanged?.invoke((mScaleFactor * 100).toInt())
        invalidate()
    }

    fun setupNewPaper(size: String, isLandscape: Boolean, bgType: BgType) {
        var w = 2100f
        var h = 2970f
        when (size) { "A3" -> { w = 2970f; h = 4200f }; "A5" -> { w = 1480f; h = 2100f } }
        if (isLandscape) { paperWidth = h; paperHeight = w } else { paperWidth = w; paperHeight = h }

        currentBgType = bgType
        initPaper()

        mScaleFactor = minScale
        mMatrix.reset()
        mMatrix.postScale(mScaleFactor, mScaleFactor)
        mMatrix.postTranslate((width - (paperWidth * mScaleFactor)) / 2f, (height - (paperHeight * mScaleFactor)) / 2f)
        mMatrix.invert(mInverseMatrix)
        invalidate()
    }

    fun getDrawingBitmap(): Bitmap? {
        if (this::canvasBitmap.isInitialized) return canvasBitmap
        return null
    }

    fun loadDrawingBitmap(loadedBitmap: Bitmap) {
        canvasBitmap = loadedBitmap.copy(Bitmap.Config.ARGB_8888, true)
        drawCanvas = Canvas(canvasBitmap)
        invalidate()
    }

    // --- RENK VE DESEN KOMBİNASYON MOTORU ---
    fun setPaperTheme(bgType: BgType, paperColorHex: String) {
        // 1. Senin seçtiğin deseni (Kareli, Çizgili vb.) uygula
        currentBgType = bgType

        // 2. Senin seçtiğin arka plan rengini uygula
        currentBgColor = Color.parseColor(paperColorHex)

        // 3. Çizgilerin rengini, arka plana göre "otomatik" ayarla ki görünmez olmasın!
        gridPaint.color = when (paperColorHex) {
            "#121212" -> Color.parseColor("#555555") // Siyah kağıda -> Belirgin Gri Çizgiler
            "#FFF9C4" -> Color.parseColor("#D7CCC8") // Sarı kağıda -> Kahverengi Çizgiler
            else -> Color.parseColor("#E0E0E0")      // Beyaz kağıda -> Açık Gri Çizgiler
        }

        invalidate() // Ekranı yenile
    }

    // PDF sayfasını arka plan olarak yükle — üzerine çizim yapılabilir
    fun setPdfBackground(bitmap: Bitmap) {
        post {
            pdfBackgroundBitmap?.recycle()
            // Ölçekle ve kopyala — orijinal bitmap dışarıda recycle edilebilir
            val scaled = Bitmap.createScaledBitmap(
                bitmap, paperWidth.toInt(), paperHeight.toInt(), true
            )
            pdfBackgroundBitmap = scaled.copy(Bitmap.Config.ARGB_8888, false)
            if (scaled != bitmap) scaled.recycle()
            bitmap.recycle()
            invalidate()
        }
    }

    // PDF arka planını temizle — boş sayfaya dön
    fun clearPdfBackground() {
        pdfBackgroundBitmap?.recycle()
        pdfBackgroundBitmap = null
        invalidate()
    }

    // ==========================================
    // STİCKER YAPIŞTIRMA (FLATTEN) SİSTEMİ
    // ==========================================
    // MainActivity'den çağrılır. StickerView'daki resmi
    // doğru koordinatlarla kağıt üzerine kalıcı olarak yapıştırır.
    fun flattenBitmap(bitmap: Bitmap, stickerMatrix: Matrix) {
        // Sticker'ın ekran konumunu → kağıt koordinatlarına çeviren matrix
        val combined = Matrix()
        combined.set(mInverseMatrix)      // Ekran → Kağıt dönüşümü
        combined.preConcat(stickerMatrix) // Bitmap pikselleri → Ekran dönüşümü

        // Resmi çizim tuvaline yapıştır (artık kalıcı, kalem gibi)
        drawCanvas.drawBitmap(bitmap, combined, Paint().apply { isAntiAlias = true })
        invalidate()
    }
}