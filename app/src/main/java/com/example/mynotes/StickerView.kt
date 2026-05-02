package com.example.mynotes

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.atan2
import kotlin.math.sqrt

class StickerView(context: Context) : AppCompatImageView(context) {

    var imageMatrixState = Matrix()
    private var savedMatrix = Matrix()

    private val NONE = 0
    private val DRAG = 1
    private val ZOOM = 2
    private val ROTATE_HANDLE = 3
    private var mode = NONE

    private val start = PointF()
    private val mid = PointF()
    private var oldDist = 1f
    private var prevTouchX = 0f
    private var prevTouchY = 0f
    // Toplam döndürme açısını takip eder — ekranda göstermek için
    private var currentAngleDegrees = 0f
    private var isRotating = false

    // --- DÖNDÜRME KOLU ÇİZİM BOYALARI ---
    private val HANDLE_RADIUS = 35f
    private val HANDLE_OFFSET = 90f

    private val handleFillPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val handleBorderPaint = Paint().apply {
        color = Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
    }
    private val handleLinePaint = Paint().apply {
        color = Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
        pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    }
    private val handleIconPaint = Paint().apply {
        color = Color.parseColor("#2196F3")
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
    }

    // Döndürme sırasında açıyı gösteren yazı boyası
    private val angleLabelPaint = Paint().apply {
        color = Color.WHITE
        textSize = 52f
        style = Paint.Style.FILL
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(12f, 0f, 0f, Color.parseColor("#2196F3"))
    }
    private val angleBgPaint = Paint().apply {
        color = Color.parseColor("#CC1565C0")
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    // --- SABİTLEME CALLBACK ---
    var onFlattenRequest: ((Bitmap, Matrix) -> Unit)? = null
    fun getSourceBitmap(): Bitmap? = (drawable as? BitmapDrawable)?.bitmap

    // --- UZUN BASIN ALGILAYICI ---
    private val gestureDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                // Sadece normal modda uzun basınca menüyü aç
                if (mode == NONE || mode == DRAG) showMenu()
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
        // Gölge efekti için software layer gerekli
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        bm?.let {
            post {
                val scaleW = (width * 0.5f) / it.width
                val scaleH = (height * 0.5f) / it.height
                val scale = minOf(scaleW, scaleH).coerceAtMost(1.5f)
                val dx = (width - it.width * scale) / 2f
                val dy = (height - it.height * scale) / 2f
                imageMatrixState.setScale(scale, scale)
                imageMatrixState.postTranslate(dx, dy)
                imageMatrix = imageMatrixState
                invalidate()
            }
        }
    }

    // View yeniden yerleşince matrix'i koru
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        imageMatrix = imageMatrixState
    }

    // Döndürme kolunun ekrandaki konumunu hesaplar
    private fun getHandlePos(): PointF {
        val bw = drawable?.intrinsicWidth?.toFloat() ?: return PointF(width / 2f, 0f)
        val topCenter = floatArrayOf(bw / 2f, 0f)
        imageMatrixState.mapPoints(topCenter)
        return PointF(topCenter[0], topCenter[1] - HANDLE_OFFSET)
    }

    // Resmin merkez noktasını ekran koordinatında hesaplar
    private fun getImageCenter(): PointF {
        val bw = drawable?.intrinsicWidth?.toFloat() ?: return PointF(width / 2f, height / 2f)
        val bh = drawable?.intrinsicHeight?.toFloat() ?: return PointF(width / 2f, height / 2f)
        val center = floatArrayOf(bw / 2f, bh / 2f)
        imageMatrixState.mapPoints(center)
        return PointF(center[0], center[1])
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val handle = getHandlePos()
        val center = getImageCenter()

        // Merkez'den kol'a kesikli çizgi
        canvas.drawLine(center.x, handle.y + HANDLE_OFFSET,
            handle.x, handle.y + HANDLE_RADIUS, handleLinePaint)

        // Kolun beyaz dairesi + mavi kenarlık
        canvas.drawCircle(handle.x, handle.y, HANDLE_RADIUS, handleFillPaint)
        canvas.drawCircle(handle.x, handle.y, HANDLE_RADIUS, handleBorderPaint)

        // İçine döndürme ikonu: yarım daire + ok ucu
        val iconRect = RectF(
            handle.x - 14f, handle.y - 14f,
            handle.x + 14f, handle.y + 14f
        )
        canvas.drawArc(iconRect, -200f, 260f, false, handleIconPaint)

        // Ok ucu (küçük V şeklinde)
        val arrowPath = Path()
        arrowPath.moveTo(handle.x - 6f, handle.y - 18f)
        arrowPath.lineTo(handle.x + 2f, handle.y - 14f)
        arrowPath.lineTo(handle.x - 4f, handle.y - 8f)
        canvas.drawPath(arrowPath, handleIconPaint)

        // Döndürme sırasında ortada açı göster
        if (isRotating) {
            var display = currentAngleDegrees % 360f
            if (display < 0) display += 360f

            val label = when {
                display % 90f < 2f || display % 90f > 88f -> "Tam Düz ✓"
                else -> "${String.format("%.1f", display)}°"
            }

            val cx = width / 2f
            val cy = height / 2f
            val textWidth = angleLabelPaint.measureText(label)
            val padding = 24f
            val rectLeft = cx - textWidth / 2f - padding
            val rectRight = cx + textWidth / 2f + padding
            val rectTop = cy - 44f
            val rectBottom = cy + 28f

            // Arka plan yuvarlak dikdörtgen
            canvas.drawRoundRect(rectLeft, rectTop, rectRight, rectBottom, 20f, 20f, angleBgPaint)
            canvas.drawText(label, cx, cy + 14f, angleLabelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Uzun basınca algıla
        gestureDetector.onTouchEvent(event)

        val action = event.actionMasked

        // ÇİFT PARMAK → sadece zoom
        if (event.pointerCount > 1) {
            when (action) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    oldDist = spacing(event)
                    if (oldDist > 10f) {
                        savedMatrix.set(imageMatrixState)
                        midPoint(mid, event)
                        mode = ZOOM
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == ZOOM) {
                        val newDist = spacing(event)
                        if (newDist > 10f) {
                            imageMatrixState.set(savedMatrix)
                            val scale = newDist / oldDist
                            imageMatrixState.postScale(scale, scale, mid.x, mid.y)
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> mode = NONE
            }
            imageMatrix = imageMatrixState
            invalidate()
            return true
        }

        // TEK PARMAK
        val touchX = event.x
        val touchY = event.y
        val handle = getHandlePos()
        val distToHandle = sqrt(
            (touchX - handle.x) * (touchX - handle.x) +
                    (touchY - handle.y) * (touchY - handle.y)
        )

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (distToHandle < HANDLE_RADIUS * 2.8f) {
                    // Döndürme koluna dokunuldu
                    mode = ROTATE_HANDLE
                    isRotating = true
                    prevTouchX = touchX
                    prevTouchY = touchY
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else {
                    // Resme dokunuldu → sürükleme
                    val inverse = Matrix()
                    imageMatrixState.invert(inverse)
                    val tp = floatArrayOf(touchX, touchY)
                    inverse.mapPoints(tp)
                    val bw = drawable?.intrinsicWidth ?: 0
                    val bh = drawable?.intrinsicHeight ?: 0
                    if (tp[0] < 0 || tp[0] > bw || tp[1] < 0 || tp[1] > bh) return false
                    mode = DRAG
                    savedMatrix.set(imageMatrixState)
                    start.set(touchX, touchY)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                when (mode) {
                    DRAG -> {
                        imageMatrixState.set(savedMatrix)
                        imageMatrixState.postTranslate(touchX - start.x, touchY - start.y)
                    }
                    ROTATE_HANDLE -> {
                        val imgCenter = getImageCenter()
                        val prevAngle = atan2(
                            (prevTouchY - imgCenter.y).toDouble(),
                            (prevTouchX - imgCenter.x).toDouble()
                        )
                        val currAngle = atan2(
                            (touchY - imgCenter.y).toDouble(),
                            (touchX - imgCenter.x).toDouble()
                        )
                        val delta = Math.toDegrees(currAngle - prevAngle).toFloat()
                        imageMatrixState.postRotate(delta, imgCenter.x, imgCenter.y)
                        currentAngleDegrees += delta // Toplam açıyı güncelle
                        prevTouchX = touchX
                        prevTouchY = touchY
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mode = NONE
                isRotating = false // Açı göstergesini kapat
                invalidate()
            }
        }

        imageMatrix = imageMatrixState
        invalidate()
        return true
    }

    private fun showMenu() {
        val parentGroup = parent as? ViewGroup ?: return
        AlertDialog.Builder(context)
            .setTitle("Resim Seçenekleri")
            .setItems(arrayOf("🗑️ Sil (Çöpe At)", "📌 Kağıda Sabitle (Üzerine Çiz)")) { _, which ->
                when (which) {
                    0 -> parentGroup.removeView(this)
                    1 -> {
                        getSourceBitmap()?.let { onFlattenRequest?.invoke(it, imageMatrixState) }
                        parentGroup.removeView(this)
                    }
                }
            }
            .show()
    }

    private fun spacing(event: MotionEvent): Float {
        val x = event.getX(0) - event.getX(1)
        val y = event.getY(0) - event.getY(1)
        return sqrt(x * x + y * y)
    }

    private fun midPoint(point: PointF, event: MotionEvent) {
        point.set((event.getX(0) + event.getX(1)) / 2f,
            (event.getY(0) + event.getY(1)) / 2f)
    }
}