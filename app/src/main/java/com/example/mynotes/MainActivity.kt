package com.example.mynotes

import android.app.AlertDialog
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.FileOutputStream
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.ProgressDialog

class MainActivity : AppCompatActivity() {

    private lateinit var drawView: DrawView
    // Defterin kimliğini tutacak değişken
    private var currentNotebookId: String? = null
    private lateinit var btnPen: ImageButton
    private lateinit var btnHighlighter: ImageButton
    private lateinit var btnEraser: ImageButton
    private lateinit var colorPaletteContainer: LinearLayout

    // --- ÇOKLU SAYFA DEĞİŞKENLERİ (YENİ SİSTEM) ---
    private var currentPage = 1
    private var totalPages = 1

    private var mediaPlayer: android.media.MediaPlayer? = null
    private var isPlaying = false

    private val RECORD_AUDIO_REQUEST_CODE = 101
    private var mediaRecorder: android.media.MediaRecorder? = null
    private var isRecording = false
    private var audioFilePath: String = ""

    private val colorList = mutableListOf(
        "#000000", "#424242", "#F44336", "#FF9800", "#FFEB3B", "#4CAF50", "#2196F3", "#9C27B0"
    )
    private var selectedColorIndex = 0
    private var currentNotebookName = "Varsayilan"
    // Açık sticky note'ların listesi
    private val stickyNotes = mutableListOf<StickyNoteView>()
    // PDF sayfa arka planlarını takip eder — hangi sayfalarda PDF var
    private val pdfPageMap = mutableMapOf<Int, String>() // sayfa no → pdf dosya yolu

    // ==========================================
    // FOTOĞRAF VE PDF SEÇİCİLER
    // ==========================================
    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            try {
                val inputStream = contentResolver.openInputStream(it)
                val bitmap = BitmapFactory.decodeStream(inputStream)
                if (bitmap != null) {
                    val pageContainer = findViewById<FrameLayout>(R.id.pageContainer)
                    val sticker = StickerView(this)
                    sticker.setImageBitmap(bitmap)

                    val params = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    params.gravity = android.view.Gravity.CENTER
                    sticker.layoutParams = params

                    // Sabitleme callback'ini bağla: resim yapıştırılacağında DrawView'a haber ver
                    sticker.onFlattenRequest = { bitmap, matrix ->
                        drawView.flattenBitmap(bitmap, matrix)
                    }
                    pageContainer.addView(sticker)
                    saveNotebookData()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Resim yüklenemedi!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickPdfLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { importPdfAsPages(it) }
    }

    // Yeni sticky note oluştur ve sayfaya ekle
    private fun addStickyNote() {
        val pageContainer = findViewById<FrameLayout>(R.id.pageContainer)
        val note = StickyNoteView(this)

        // pinX ve pinY'yi margin yerine direkt set et — ışınlanma olmaz
        note.pinX = (pageContainer.width / 2 - 36).toFloat().coerceAtLeast(100f)
        note.pinY = (pageContainer.height / 3).toFloat().coerceAtLeast(100f)

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        note.layoutParams = lp

        note.onDeleteRequest = {
            pageContainer.removeView(note)
            stickyNotes.remove(note)
        }
        pageContainer.addView(note)
        stickyNotes.add(note)
    }

    private fun saveDrawingToStorage() {
        val id = currentNotebookId ?: return
        val bitmap = drawView.getDrawingBitmap() ?: return

        // İŞTE ÇÖZÜM: Kaydetme işlemini arka plana (Thread) alıyoruz.
        // Artık ekranı kapattığında uygulama asla donmayacak!
        Thread {
            try {
                val file = java.io.File(applicationContext.filesDir, "$id.png")
                val outputStream = java.io.FileOutputStream(file)
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                outputStream.flush()
                outputStream.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun loadDrawingFromStorage() {
        val id = currentNotebookId ?: return
        try {
            // Kasaya bak, bu ID ile kaydedilmiş bir PNG var mı?
            val file = java.io.File(filesDir, "$id.png")
            if (file.exists()) {
                // Varsa resmi oku ve DrawView'a gönder
                val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                if (bitmap != null) {
                    drawView.loadDrawingBitmap(bitmap)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemUI()
        setContentView(R.layout.activity_main)

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Defterden Çıkış")
                    .setMessage("Defteri kaydedip çıkmak istiyor musunuz?")
                    .setPositiveButton("Kaydet ve Çık") { _, _ ->
                        saveAndExit()
                    }
                    .setNegativeButton("İptal", null)
                    .show()
            }
        })

        currentNotebookName = intent.getStringExtra("NOTEBOOK_NAME") ?: "Varsayilan"

        drawView = findViewById(R.id.drawView)
        btnPen = findViewById(R.id.btnPen)
        btnHighlighter = findViewById(R.id.btnHighlighter)
        btnEraser = findViewById(R.id.btnEraser)
        colorPaletteContainer = findViewById(R.id.colorPaletteContainer)

        val btnClear = findViewById<ImageButton>(R.id.btnClear)
        // Undo/Redo butonlarını bağla
        val btnUndo = findViewById<ImageButton>(R.id.btnUndo)
        val btnRedo = findViewById<ImageButton>(R.id.btnRedo)

        btnUndo.setOnClickListener { drawView.undo() }
        btnRedo.setOnClickListener { drawView.redo() }
        val btnSave = findViewById<ImageButton>(R.id.btnSave)
        val btnBackground = findViewById<ImageButton>(R.id.btnBackground)
        val btnBackToHome = findViewById<ImageButton>(R.id.btnBackToHome)
        val btnAddColor = findViewById<ImageButton>(R.id.btnAddColor)
        val btnPlayAudio = findViewById<ImageButton>(R.id.btnPlayAudio)

        btnAddColor.setOnClickListener { showColorPickerDialog() }

        val hasRecordings = externalCacheDir?.listFiles { file -> file.extension == "3gp" }?.isNotEmpty() == true
        if (hasRecordings) btnPlayAudio.visibility = android.view.View.VISIBLE

        btnPlayAudio.setOnClickListener {
            if (this@MainActivity.isPlaying) stopPlaying() else showRecordingsList()
        }

        val btnLasso = findViewById<ImageButton>(R.id.btnLasso)

        btnLasso.setOnClickListener {
            // DrawView'daki modun tersini al (Açıksa kapat, kapalıysa aç)
            val currentStatus = drawView.isLassoActive()
            drawView.setLassoMode(!currentStatus)

            if (!currentStatus) {
                btnLasso.setColorFilter(Color.BLUE) // Aktifken mavi yap
                Toast.makeText(this, "Kement: Alanı Seçin", Toast.LENGTH_SHORT).show()
            } else {
                btnLasso.clearColorFilter() // Kapalıyken rengi temizle
            }
        }

        // --- SAYFA YÖNETİMİ BUTONLARI ---
        val btnPrevPage = findViewById<android.widget.ImageButton>(R.id.btnPrevPage)
        val btnNextPage = findViewById<android.widget.ImageButton>(R.id.btnNextPage)
        val tvPageNumber = findViewById<android.widget.TextView>(R.id.tvPageNumber)

        updatePageUI(tvPageNumber)

        btnNextPage.setOnClickListener {
            showUiTemporarily()
            // Önce kaydet, kayıt bitince sonraki sayfayı yükle (donma olmaz)
            saveCurrentPageToCache {
                currentPage++
                if (currentPage > totalPages) {
                    totalPages = currentPage
                    Toast.makeText(this, "Yeni Sayfa Eklendi 📄", Toast.LENGTH_SHORT).show()
                }
                loadPageFromCache(currentPage)
                updatePageUI(tvPageNumber)
            }
        }

        // Eğer önceki ekrandan yeni defter ayarları geldiyse:
        if (intent.hasExtra("NOTEBOOK_ID")) {
            currentNotebookId = intent.getStringExtra("NOTEBOOK_ID") // ID'yi hafızaya al!

            val size = intent.getStringExtra("PAPER_SIZE") ?: "A4"
            val isLandscape = intent.getBooleanExtra("IS_LANDSCAPE", false)
            val styleString = intent.getStringExtra("PAPER_STYLE") ?: "PLAIN"

            // YENİ 1: Kağıt rengini HomeActivity'den alıyoruz!
            val paperColor = intent.getStringExtra("PAPER_COLOR") ?: "#FFFFFF"

            val style = when (styleString) {
                "LINED_SMALL" -> DrawView.BgType.LINED_SMALL
                "LINED_MEDIUM" -> DrawView.BgType.LINED_MEDIUM
                "LINED_LARGE" -> DrawView.BgType.LINED_LARGE
                "SQUARED_SMALL" -> DrawView.BgType.SQUARED_SMALL
                "SQUARED_MEDIUM" -> DrawView.BgType.SQUARED_MEDIUM
                "SQUARED_LARGE" -> DrawView.BgType.SQUARED_LARGE
                else -> DrawView.BgType.PLAIN
            }

            // 1. Önce kağıdın boyutunu (A4/A3 vb.) ve yönünü (Yatay/Dikey) masaya kur!
            drawView.setupNewPaper(size, isLandscape, style)

            // 2. YENİ 2: Kağıdın rengini (Siyah/Sarı/Beyaz) ve çizgi ayarlarını masaya uygula!
            drawView.setPaperTheme(style, paperColor)
        }

        btnPrevPage.setOnClickListener {
            if (currentPage > 1) {
                showUiTemporarily()
                // Önce kaydet, kayıt bitince önceki sayfayı yükle
                saveCurrentPageToCache {
                    currentPage--
                    loadPageFromCache(currentPage)
                    updatePageUI(tvPageNumber)
                }
            }
        }

        // --- ZOOM UI VE KİLİT SİSTEMİ ---
        val tvZoomPercent = findViewById<TextView>(R.id.tvZoomPercent)
        val btnZoomLock = findViewById<ImageButton>(R.id.btnZoomLock)
        val btnFavoriteZoom = findViewById<ImageButton>(R.id.btnFavoriteZoom)
        var favoriteZoom: Float? = null

        drawView.onZoomChanged = { percent ->
            tvZoomPercent.text = "%$percent"
            showUiTemporarily()
        }

        btnZoomLock.setOnClickListener {
            drawView.isZoomLocked = !drawView.isZoomLocked
            if (drawView.isZoomLocked) {
                btnZoomLock.setColorFilter(Color.RED)
                Toast.makeText(this, "Zoom Kilitlendi 🔒", Toast.LENGTH_SHORT).show()
                // Zoom kilitliyken UI daima görünür kalsın
                showUiTemporarily()
            } else {
                btnZoomLock.setColorFilter(Color.parseColor("#333333"))
                Toast.makeText(this, "Zoom Kilidi Açıldı 🔓", Toast.LENGTH_SHORT).show()
                // Kilit açılınca normal fade davranışına dön
                showUiTemporarily()
            }
        }

        btnFavoriteZoom.setOnClickListener {
            if (favoriteZoom != null) {
                drawView.applyZoom(favoriteZoom!!)
                Toast.makeText(this, "Favori Zooma Gidildi ⭐", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Önce yıldıza UZUN BASARAK favori zoom belirle!", Toast.LENGTH_LONG).show()
            }
        }

        btnFavoriteZoom.setOnLongClickListener {
            favoriteZoom = drawView.getCurrentScale()
            btnFavoriteZoom.setImageResource(android.R.drawable.btn_star_big_on)
            Toast.makeText(this, "Şu anki yakınlaşma Favorilere kaydedildi! ⭐", Toast.LENGTH_SHORT).show()
            true
        }

        // EKLENEN BUTONLAR (FOTO VE PDF)
        val btnAddImage = findViewById<ImageButton>(R.id.btnAddImage)
        val btnAddPdf = findViewById<ImageButton>(R.id.btnAddPdf)
        val tvSizeValue = findViewById<TextView>(R.id.tvSizeValue)
        val seekBarSize = findViewById<SeekBar>(R.id.seekBarSize)

        drawView.post { loadNotebookData() }

        drawView.onToolSizeChanged = { size ->
            seekBarSize.progress = size
            tvSizeValue.text = size.toString()
        }

        // Ok butonuna basılınca da aynı "Kaydet ve Çık" sorusunu sor
        btnBackToHome.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Defterden Çıkış")
                .setMessage("Defteri kaydedip çıkmak istiyor musunuz?")
                .setPositiveButton("Kaydet ve Çık") { _, _ ->
                    saveAndExit()
                }
                .setNegativeButton("İptal", null)
                .show()
        }

        btnBackground.setOnClickListener {
            val options = arrayOf("Düz Beyaz Kağıt", "Sarı Çizgili Defter", "Koyu Kareli (Gece Modu)")
            AlertDialog.Builder(this)
                .setTitle("Arka Plan Seç")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> drawView.setBackgroundStyle(DrawView.BgType.PLAIN, "#FFFFFF", "#E0E0E0")
                        1 -> drawView.setBackgroundStyle(DrawView.BgType.LINED_MEDIUM, "#FFFDE7", "#E6DDB2")
                        2 -> drawView.setBackgroundStyle(DrawView.BgType.SQUARED_MEDIUM, "#1E1E1E", "#333333")
                    }
                }
                .show()
        }

        btnSave.setOnClickListener { saveDrawingToGallery() }

        btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Sayfayı Temizle")
                .setMessage("Tüm çizimler silinecek.")
                .setPositiveButton("EMİNİM") { _, _ -> drawView.clearCanvas() }
                .setNegativeButton("İPTAL", null)
                .show()
        }

        btnPen.setOnClickListener { drawView.setNormalPen(); setActiveButton(btnPen) }
        btnHighlighter.setOnClickListener { drawView.setHighlighter(); setActiveButton(btnHighlighter) }
        btnEraser.setOnClickListener { drawView.setEraser(true); setActiveButton(btnEraser) }

        // Silgi bırakınca önceki araca dön — fosforluysa fosforlu, kalemse kalem
        drawView.onEraserFinished = {
            if (drawView.lastToolBeforeEraser == 1) {
                drawView.setHighlighter()
                setActiveButton(btnHighlighter)
            } else {
                drawView.setNormalPen()
                setActiveButton(btnPen)
            }
        }

        btnAddImage.setOnClickListener { pickImageLauncher.launch("image/*") }
        // Sticky note butonu
        val btnStickyNote = findViewById<ImageButton>(R.id.btnStickyNote)
        btnStickyNote.setOnClickListener { addStickyNote() }
        btnAddPdf.setOnClickListener { pickPdfLauncher.launch("application/pdf") }

        // Kaydedilmiş renkleri yükle, sonra paleti çiz
        loadColorList()
        renderColorPalette()

        seekBarSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    drawView.setBrushSize(progress.toFloat())
                    tvSizeValue.text = progress.toString()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        setActiveButton(btnPen)
        drawView.setNormalPen()

        val btnRecordAudio = findViewById<ImageButton>(R.id.btnRecordAudio)
        btnRecordAudio.setOnClickListener {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), RECORD_AUDIO_REQUEST_CODE)
            } else {
                if (isRecording) {
                    stopRecording()
                    btnRecordAudio.setColorFilter(android.graphics.Color.DKGRAY)
                } else {
                    startRecording()
                    btnRecordAudio.setColorFilter(android.graphics.Color.RED)
                }
            }
        }
    }

    // MainActivity.kt içindeki yardımcı fonksiyon (Sınıfın içine ekle)
    private fun showNewNotebookSetupDialog() {

        val paperSizes = arrayOf("A4 (Standart)", "A3 (Büyük)", "A5 (Küçük)")
        val paperStyles = arrayOf("Düz Beyaz", "Çizgili", "Kareli")

        var selectedSizeIndex = 0
        var selectedStyleIndex = 0

        // Basit bir AlertDialog ile soruyoruz
        val builder = AlertDialog.Builder(this)
        builder.setTitle("Defter Ayarları")

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 40)
        }

        val tvSize = TextView(this).apply { text = "Kağıt Boyutu:"; textSize = 16f; setPadding(0,0,0,20) }
        val spinnerSize = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, paperSizes)
        }

        val tvStyle = TextView(this).apply { text = "\nKağıt Türü:"; textSize = 16f; setPadding(0,20,0,20) }
        val spinnerStyle = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, paperStyles)
        }

        layout.addView(tvSize)
        layout.addView(spinnerSize)
        layout.addView(tvStyle)
        layout.addView(spinnerStyle)

        builder.setView(layout)
        builder.setCancelable(false) // Seçim yapmadan çıkamasın

        builder.setPositiveButton("Oluştur") { _, _ ->
            selectedSizeIndex = spinnerSize.selectedItemPosition
            selectedStyleIndex = spinnerStyle.selectedItemPosition

            // 1. Boyutu Ayarla
            when (selectedSizeIndex) {
                0 -> drawView.setPaperSize("A4")
                1 -> drawView.setPaperSize("A3")
                2 -> drawView.setPaperSize("A5")
            }

            // 2. Stili Ayarla
            when (selectedStyleIndex) {
                0 -> drawView.setBackgroundStyle(DrawView.BgType.PLAIN, "#FFFFFF")
                1 -> drawView.setBackgroundStyle(DrawView.BgType.LINED_MEDIUM, "#FFFDE7", "#E6DDB2") // Sarımsı çizgili
                2 -> drawView.setBackgroundStyle(DrawView.BgType.SQUARED_MEDIUM, "#FFFFFF", "#E0E0E0") // Beyaz kareli
            }

            Toast.makeText(this, "Defterin hazır! 📓", Toast.LENGTH_SHORT).show()
        }

        builder.show()
    }

    // ==========================================
    // YENİ PDF SİSTEMİ — Tüm sayfalar deftere aktarılır
    // ==========================================
    private fun importPdfAsPages(uri: Uri) {
        val id = currentNotebookId ?: return

        val progressDialog = ProgressDialog(this)
        progressDialog.setMessage("PDF yükleniyor, lütfen bekleyin...")
        progressDialog.setCancelable(false)
        progressDialog.show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fileDescriptor = contentResolver.openFileDescriptor(uri, "r") ?: return@launch
                val pdfRenderer = PdfRenderer(fileDescriptor)
                val pageCount = pdfRenderer.pageCount

                // Mevcut sayfayı önce Main thread'de al, sonra IO'da kaydet
                val currentBitmap = withContext(Dispatchers.Main) {
                    drawView.getBitmapToSave()
                }
                val currentFile = File(filesDir, "${id}_page_$currentPage.png")
                FileOutputStream(currentFile).use {
                    currentBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                currentBitmap.recycle()

                // PDF sayfalarını deftere ekle
                // İlk PDF sayfası mevcut sayfanın üstüne gelir
                var targetPage = currentPage

                for (i in 0 until pageCount) {
                    val page = pdfRenderer.openPage(i)

                    // PDF sayfasını yüksek kalitede render et
                    val bmp = Bitmap.createBitmap(
                        page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()

                    // PDF arka plan dosyasını kaydet
                    val pdfBgFile = File(filesDir, "${id}_page_${targetPage}_pdf.png")
                    FileOutputStream(pdfBgFile).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }

                    // Çizim katmanını boş oluştur (PDF üzerine çizim için)
                    val emptyBitmap = Bitmap.createBitmap(
                        bmp.width, bmp.height, Bitmap.Config.ARGB_8888
                    )
                    val drawFile = File(filesDir, "${id}_page_${targetPage}.png")
                    if (!drawFile.exists()) {
                        FileOutputStream(drawFile).use { out ->
                            emptyBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    }
                    emptyBitmap.recycle()
                    bmp.recycle()

                    // Toplam sayfa sayısını güncelle
                    if (targetPage > totalPages) totalPages = targetPage

                    targetPage++
                }

                pdfRenderer.close()
                fileDescriptor.close()

                // Toplam sayfa sayısını kaydet
                val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
                prefs.edit()
                    .putInt("${id}_totalPages", totalPages)
                    .apply()

                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    // Mevcut sayfayı yeniden yükle — PDF arka planıyla
                    loadPageFromCache(currentPage)
                    val tvPageNumber = findViewById<android.widget.TextView>(R.id.tvPageNumber)
                    updatePageUI(tvPageNumber)
                    Toast.makeText(
                        this@MainActivity,
                        "✅ PDF yüklendi: $pageCount sayfa eklendi",
                        Toast.LENGTH_SHORT
                    ).show()
                }

            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    Toast.makeText(this@MainActivity, "PDF yüklenemedi!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun saveNotebookData() {
        val id = currentNotebookId ?: return
        try {
            val bitmap = drawView.getDrawingLayer()
            val file = File(filesDir, "${id}_page_$currentPage.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Deftere girilince çağrılır — Kaydedilmiş sayfaları ve sayfa sayısını yükler
    private fun loadNotebookData() {
        val id = currentNotebookId ?: return

        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)

        // Kaç sayfa vardı ve en son hangi sayfadaydık?
        totalPages = prefs.getInt("${id}_totalPages", 1)
        currentPage = prefs.getInt("${id}_lastPage", 1)

        // O sayfayı yükle
        val file = java.io.File(filesDir, "${id}_page_$currentPage.png")
        if (file.exists()) {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            drawView.loadDrawingLayer(bitmap)
        }

        // Sayfa numarası yazısını güncelle
        val tvPageNumber = findViewById<android.widget.TextView>(R.id.tvPageNumber)
        updatePageUI(tvPageNumber)
    }
    // ==========================================
    // YARDIMCI VE TASARIM FONKSİYONLARI
    // ==========================================
    private fun setActiveButton(activeButton: ImageButton) {
        btnPen.setBackgroundColor(Color.TRANSPARENT)
        btnHighlighter.setBackgroundColor(Color.TRANSPARENT)
        btnEraser.setBackgroundColor(Color.TRANSPARENT)
        activeButton.setBackgroundColor(Color.parseColor("#D3D3D3"))
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    // Renk paletini SharedPreferences'a kaydeder
    private fun saveColorList() {
        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
        prefs.edit().putString("colorPalette", colorList.joinToString(",")).apply()
    }

    // SharedPreferences'tan renk paletini yükler
    // Kayıt yoksa varsayılan 8 rengi kullan
    private fun loadColorList() {
        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
        val saved = prefs.getString("colorPalette", null)
        if (!saved.isNullOrEmpty()) {
            colorList.clear()
            colorList.addAll(saved.split(","))
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun renderColorPalette() {
        colorPaletteContainer.removeAllViews()
        val size = dpToPx(40)
        val margin = dpToPx(12)

        for (i in colorList.indices) {
            val hexColor = colorList[i]
            val card = CardView(this)
            val params = LinearLayout.LayoutParams(size, size)
            params.setMargins(0, dpToPx(5), margin, dpToPx(5))
            card.layoutParams = params
            card.radius = size / 2f
            card.setCardBackgroundColor(Color.parseColor(hexColor))

            if (i == selectedColorIndex) {
                card.scaleX = 1.3f; card.scaleY = 1.3f
                card.cardElevation = dpToPx(8).toFloat()
            } else {
                card.scaleX = 1.0f; card.scaleY = 1.0f
                card.cardElevation = dpToPx(4).toFloat()
            }

            card.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Rengi Sil")
                    .setMessage("Bu rengi paletten silmek istiyor musun?")
                    .setPositiveButton("SİL") { _, _ ->
                        colorList.removeAt(i)
                        selectedColorIndex = 0
                        drawView.setColor(colorList[0])
                        saveColorList() // Silme işlemini kaydet
                        renderColorPalette()
                    }
                    .setNegativeButton("İPTAL", null)
                    .show()
                true
            }

            card.setOnClickListener {
                if (selectedColorIndex == i && drawView.currentTool == 1) {
                    // Fosforlu moddayken seçili renge tekrar basınca ayar dialogu aç
                    showHighlighterAdjustDialog()
                } else {
                    selectedColorIndex = i
                    drawView.setColor(hexColor)
                    if (drawView.currentTool != 1) setActiveButton(btnPen)
                    renderColorPalette()
                }
            }
            colorPaletteContainer.addView(card)
        }
    }

    private fun saveDrawingToGallery() {
        val bitmap = drawView.getDrawingLayer()
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Notum_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MyNotes")
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { outputStream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                Toast.makeText(this, "Çizim Galeriye Kaydedildi!", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showHighlighterAdjustDialog() {
        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 48, 64, 48)
        }

        // Önizleme şeridi
        val preview = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 80
            ).also { it.bottomMargin = dpToPx(16) }
        }
        dialogView.addView(preview)

        // Başlangıç değerleri
        var currentAlpha = drawView.highlighterAlpha
        val hsv = FloatArray(3)
        Color.colorToHSV(Color.parseColor(colorList[selectedColorIndex]), hsv)
        var currentBrightness = hsv[2]

        fun updatePreview() {
            val previewHsv = FloatArray(3)
            Color.colorToHSV(Color.parseColor(colorList[selectedColorIndex]), previewHsv)
            previewHsv[2] = currentBrightness
            val previewColor = Color.HSVToColor(currentAlpha, previewHsv)
            preview.setBackgroundColor(previewColor)
        }
        updatePreview()

        // Şeffaflık slider
        val tvAlpha = TextView(this).apply {
            text = "Şeffaflık: $currentAlpha"
            textSize = 15f
            setPadding(0, 0, 0, dpToPx(6))
        }
        val sbAlpha = SeekBar(this).apply {
            max = 220
            progress = currentAlpha
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    // Min 20 — tamamen şeffaf olmasın
                    currentAlpha = maxOf(20, v)
                    tvAlpha.text = "Şeffaflık: $currentAlpha"
                    updatePreview()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        // Parlaklık slider
        val tvBrightness = TextView(this).apply {
            text = "Parlaklık: ${(currentBrightness * 100).toInt()}%"
            textSize = 15f
            setPadding(0, dpToPx(16), 0, dpToPx(6))
        }
        val sbBrightness = SeekBar(this).apply {
            max = 100
            progress = (currentBrightness * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    currentBrightness = maxOf(20, v) / 100f
                    tvBrightness.text = "Parlaklık: ${(currentBrightness * 100).toInt()}%"
                    updatePreview()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        dialogView.addView(tvAlpha)
        dialogView.addView(sbAlpha)
        dialogView.addView(tvBrightness)
        dialogView.addView(sbBrightness)

        AlertDialog.Builder(this)
            .setTitle("✏️ Fosforlu Kalem Ayarı")
            .setView(dialogView)
            .setPositiveButton("Uygula") { _, _ ->
                drawView.setHighlighterAppearance(currentAlpha, currentBrightness)
                setActiveButton(btnHighlighter)
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun showColorPickerDialog() {
        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 64, 64, 64)
        }

        val colorPreview = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 250)
            setBackgroundColor(Color.BLACK)
        }
        dialogView.addView(colorPreview)

        var r = 0; var g = 0; var b = 0

        fun updateColor() {
            val hex = String.format("#%02X%02X%02X", r, g, b)
            colorPreview.setBackgroundColor(Color.parseColor(hex))
        }

        val addSeekBar = { label: String ->
            val tv = TextView(this).apply {
                text = label
                textSize = 16f
                setPadding(0, 32, 0, 8)
            }
            val sb = SeekBar(this).apply {
                max = 255
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        when (label) {
                            "Kırmızı (Red)" -> r = progress
                            "Yeşil (Green)" -> g = progress
                            "Mavi (Blue)" -> b = progress
                        }
                        updateColor()
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            dialogView.addView(tv)
            dialogView.addView(sb)
        }

        addSeekBar("Kırmızı (Red)")
        addSeekBar("Yeşil (Green)")
        addSeekBar("Mavi (Blue)")

        AlertDialog.Builder(this)
            .setTitle("Kendi Rengini Yarat")
            .setView(dialogView)
            .setPositiveButton("Palete Ekle") { _, _ ->
                val selectedHex = String.format("#%02X%02X%02X", r, g, b)
                if (!colorList.contains(selectedHex)) {
                    colorList.add(selectedHex)
                    selectedColorIndex = colorList.size - 1
                    drawView.setColor(selectedHex)
                    setActiveButton(btnPen)
                    saveColorList() // Yeni rengi kaydet
                    renderColorPalette()
                } else {
                    Toast.makeText(this, "Bu renk zaten paletinde var!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    // ==========================================
    // SES KAYIT SİSTEMİ
    // ==========================================
    private fun startRecording() {
        audioFilePath = "${externalCacheDir?.absolutePath}/ders_kaydi_${System.currentTimeMillis()}.3gp"
        mediaRecorder = android.media.MediaRecorder().apply {
            setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
            setOutputFormat(android.media.MediaRecorder.OutputFormat.THREE_GPP)
            setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AMR_NB)
            setOutputFile(audioFilePath)
            try {
                prepare()
                start()
                isRecording = true
                Toast.makeText(this@MainActivity, "🎙️ Kayıt Başladı!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@MainActivity, "Kayıt başlatılamadı!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopRecording() {
        try {
            mediaRecorder?.apply {
                stop()
                release()
            }
            mediaRecorder = null
            this@MainActivity.isRecording = false
            showRenameDialog(audioFilePath)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun startPlaying() {
        if (audioFilePath.isEmpty()) return
        val btnPlayAudio = findViewById<ImageButton>(R.id.btnPlayAudio)
        mediaPlayer = android.media.MediaPlayer().apply {
            try {
                setDataSource(audioFilePath)
                prepare()
                start()
                this@MainActivity.isPlaying = true
                btnPlayAudio.setImageResource(android.R.drawable.ic_media_pause)
                setOnCompletionListener { stopPlaying() }
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@MainActivity, "Ses çalınamadı!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopPlaying() {
        val btnPlayAudio = findViewById<ImageButton>(R.id.btnPlayAudio)
        mediaPlayer?.release()
        mediaPlayer = null
        isPlaying = false
        btnPlayAudio.setImageResource(android.R.drawable.ic_media_play)
    }

    private fun showRenameDialog(currentPath: String) {
        val editText = android.widget.EditText(this).apply {
            hint = "Örn: Fizik Dersi 1. Bölüm"
            setPadding(50, 50, 50, 50)
        }
        AlertDialog.Builder(this)
            .setTitle("🎙️ Kaydı Kaydet")
            .setMessage("Bu ses kaydı için bir isim belirleyin:")
            .setView(editText)
            .setCancelable(false)
            .setPositiveButton("Kaydet") { _, _ ->
                val newName = editText.text.toString().trim()
                if (newName.isNotEmpty()) {
                    val oldFile = java.io.File(currentPath)
                    val newFile = java.io.File(oldFile.parent, "$newName.3gp")
                    oldFile.renameTo(newFile)
                    Toast.makeText(this, "💾 Kaydedildi: $newName", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "💾 İsimsiz kaydedildi", Toast.LENGTH_SHORT).show()
                }
                findViewById<ImageButton>(R.id.btnPlayAudio).visibility = android.view.View.VISIBLE
            }
            .setNegativeButton("İptal (Sil)") { _, _ ->
                java.io.File(currentPath).delete()
                Toast.makeText(this, "🗑️ Kayıt silindi", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showRecordingsList() {
        val directory = externalCacheDir ?: return
        val files = directory.listFiles { file -> file.extension == "3gp" }
            ?.sortedByDescending { it.lastModified() }
            ?.toMutableList()

        if (files == null || files.isEmpty()) {
            Toast.makeText(this, "Henüz hiç kayıt yok!", Toast.LENGTH_SHORT).show()
            return
        }

        // Her satırda ses adı + silme butonu olan özel liste
        val adapter = object : android.widget.ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_1,
            files.map { it.nameWithoutExtension }.toMutableList()
        ) {
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                // Satır düzeni: [▶ Ses Adı] [🗑️]
                val row = android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    setPadding(40, 20, 20, 20)
                }

                val nameText = android.widget.TextView(context).apply {
                    text = getItem(position)
                    textSize = 16f
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                }

                val deleteBtn = android.widget.ImageButton(context).apply {
                    setImageResource(android.R.drawable.ic_menu_delete)
                    background = null
                    setPadding(20, 0, 20, 0)
                }

                row.addView(nameText)
                row.addView(deleteBtn)

                // Silme butonuna basınca
                deleteBtn.setOnClickListener {
                    val fileToDelete = files[position]
                    AlertDialog.Builder(context)
                        .setTitle("Kaydı Sil")
                        .setMessage("\"${fileToDelete.nameWithoutExtension}\" silinsin mi?")
                        .setPositiveButton("Sil") { _, _ ->
                            fileToDelete.delete()
                            files.removeAt(position)
                            remove(getItem(position))
                            notifyDataSetChanged()
                            Toast.makeText(context, "🗑️ Kayıt silindi", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("İptal", null)
                        .show()
                }
                return row
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("🎧 Kayıtları Dinle")
            .setAdapter(adapter) { _, which ->
                audioFilePath = files[which].absolutePath
                startPlaying()
            }
            .setNegativeButton("Kapat", null)
            .create()
        dialog.show()
    }

    // Sayfayı arka planda kaydeder, bitince onComplete() çağırır
    // Ana thread donmaz, büyük sayfalarda bile akıcı çalışır
    private fun saveCurrentPageToCache(onComplete: (() -> Unit)? = null) {
        val id = currentNotebookId ?: return

        // Bitmap'i HEMEN al (UI nesnesi, ana thread'de olmalı)
        val bitmap = drawView.getBitmapToSave()

        // Dosyaya yazmayı arka plana taşı
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val file = java.io.File(filesDir, "${id}_page_$currentPage.png")
                val outputStream = java.io.FileOutputStream(file)
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, outputStream)
                outputStream.flush()
                outputStream.close()
                bitmap.recycle()
            } catch (e: Exception) {
                e.printStackTrace()
            }
            // Kayıt bitti, ana thread'e geri dön ve sonraki işlemi başlat
            withContext(Dispatchers.Main) {
                onComplete?.invoke()
            }
        }
    }

    private fun loadPageFromCache(pageNumber: Int) {
        val id = currentNotebookId ?: return

        // Önce PDF arka planını kontrol et
        val pdfFile = java.io.File(filesDir, "${id}_page_${pageNumber}_pdf.png")
        if (pdfFile.exists()) {
            val pdfBitmap = android.graphics.BitmapFactory.decodeFile(pdfFile.absolutePath)
            if (pdfBitmap != null) {
                // recycle ETME — setPdfBackground post{} ile async çalışıyor
                // bitmap'i DrawView kendi yönetir
                drawView.setPdfBackground(pdfBitmap)
            }
        } else {
            // PDF yoksa arka planı temizle
            drawView.clearPdfBackground()
        }

        // Çizim katmanını yükle
        val file = java.io.File(filesDir, "${id}_page_$pageNumber.png")
        if (file.exists()) {
            val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            drawView.loadDrawingLayer(bitmap)
        } else {
            drawView.clearCanvas()
        }
    }

    private fun updatePageUI(tvPageNumber: android.widget.TextView) {
        tvPageNumber.text = "Sayfa $currentPage / $totalPages"
    }

    // Zoom ve sayfa UI'ını geçici olarak gösterir — 2 saniye sonra solar
    private val uiHideHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var uiHideRunnable: Runnable? = null

    private fun showUiTemporarily() {
        val zoomIndicator = findViewById<android.view.View>(R.id.zoomIndicator) ?: return
        val pagingMenuView = findViewById<android.view.View>(R.id.pagingMenu) ?: return

        // Zoom kilitliyse UI daima görünür kalsın — gizleme
        if (drawView.isZoomLocked) {
            uiHideRunnable?.let { uiHideHandler.removeCallbacks(it) }
            zoomIndicator.alpha = 1f
            zoomIndicator.visibility = android.view.View.VISIBLE
            pagingMenuView.alpha = 1f
            pagingMenuView.visibility = android.view.View.VISIBLE
            return
        }

        uiHideRunnable?.let { uiHideHandler.removeCallbacks(it) }

        zoomIndicator.alpha = 1f
        zoomIndicator.visibility = android.view.View.VISIBLE
        pagingMenuView.alpha = 1f
        pagingMenuView.visibility = android.view.View.VISIBLE

        val runnable = Runnable {
            zoomIndicator.animate().alpha(0f).setDuration(400).withEndAction {
                zoomIndicator.visibility = android.view.View.INVISIBLE
            }.start()
            pagingMenuView.animate().alpha(0f).setDuration(400).withEndAction {
                pagingMenuView.visibility = android.view.View.INVISIBLE
            }.start()
        }
        uiHideRunnable = runnable
        uiHideHandler.postDelayed(runnable, 2000)
    }

    // Defteri kaydedip ana ekrana çıkma fonksiyonu
// Önce şu anki sayfayı kaydeder, sonra toplam sayfa sayısını kaydeder, sonra çıkar
    private fun saveAndExit() {
        val progressDialog = ProgressDialog(this)
        progressDialog.setMessage("Defter Kaydediliyor, lütfen bekleyin...")
        progressDialog.setCancelable(false)
        progressDialog.show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // Şu anki sayfayı kaydet
                val id = currentNotebookId ?: "unknown"
                val bitmap = drawView.getBitmapToSave()
                val file = java.io.File(filesDir, "${id}_page_$currentPage.png")
                val fos = java.io.FileOutputStream(file)
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos)
                fos.flush()
                fos.close()
                bitmap.recycle()

                // Toplam sayfa sayısını ve en son hangi sayfada olduğumuzu kaydet
                val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
                prefs.edit()
                    .putInt("${id}_totalPages", totalPages)
                    .putInt("${id}_lastPage", currentPage) // En son hangi sayfadaydık
                    .apply()

            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                finish()
            }
        }
    }
}