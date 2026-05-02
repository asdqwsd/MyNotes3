package com.example.mynotes

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// 1. ADIM: DEFTERİMİZİN KİMLİK KARTI
// Defter kimlik kartı — folderId hangi klasörde olduğunu belirtir
data class Notebook(
    val id: String,
    val name: String,
    val paperSize: String,
    val isLandscape: Boolean,
    val paperStyle: String,
    val paperColor: String = "#FFFFFF",
    val folderId: String = "root" // Varsayılan: ana ekran
)

// Klasör kimlik kartı
data class Folder(
    val id: String,
    val name: String
)

class HomeActivity : AppCompatActivity() {

    private val notebooks = mutableListOf<Notebook>()
    private val folders = mutableListOf<Folder>()
    private lateinit var adapter: NotebookAdapter

    // Şu an hangi klasördeyiz — "root" = ana ekran
    private var currentFolderId = "root"
    private var currentFolderName = "Defterlerim"

    override fun onCreate(savedInstanceState: Bundle?) {
        // --- 1. EKRAN OLUŞMADAN ÖNCE TEMAYI OKU VE UYGULA ---
        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val isDark = prefs.getBoolean("isDarkMode", false)
        if (isDark) {
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
        } else {
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
        }

        // --- 2. ŞİMDİ EKRANI OLUŞTUR (SADECE 1 KERE) ---
        super.onCreate(savedInstanceState)
        hideSystemUI()
        setContentView(R.layout.activity_home)

        // --- 3. AYARLAR (GECE MODU) BUTONU ---
        val btnSettings = findViewById<android.widget.ImageView>(R.id.btnSettings)
        btnSettings?.setOnClickListener {
            val currentMode = prefs.getBoolean("isDarkMode", false)
            val newMode = !currentMode
            prefs.edit().putBoolean("isDarkMode", newMode).apply()

            if (newMode) {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
            } else {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
            }
            // EKRANI YENİDEN BAŞLAT — Gece modu değişikliği ancak böyle görünür
            recreate()
        }

        // --- 4. DEFTERLERİ VE KLASÖRLERİ YÜKLE ---
        loadNotebooks()

        val recyclerView = findViewById<RecyclerView>(R.id.recyclerViewNotebooks)
        val fabAdd = findViewById<FloatingActionButton>(R.id.fabAddNotebook)

        // ID'leri güvenli şekilde al — null crash önlenir
        val btnBack = findViewById<android.widget.ImageButton>(R.id.btnFolderBack)
        val tvTitle = findViewById<android.widget.TextView>(R.id.tvHomeTitle)

        if (btnBack == null || tvTitle == null) {
            android.util.Log.e("HomeActivity", "btnFolderBack veya tvHomeTitle bulunamadı — layout kontrol et")
        }

        // --- 5. ADAPTÖRÜ BAĞLA ---
        refreshList(recyclerView, tvTitle ?: return, btnBack ?: return)

        // FAB'a basınca popup: Defter mi Klasör mü?
        fabAdd.setOnClickListener {
            // Her seferinde fresh findViewById — null crash önlenir
            val rv = findViewById<RecyclerView>(R.id.recyclerViewNotebooks)
            val tv = findViewById<android.widget.TextView>(R.id.tvHomeTitle)
            val btn = findViewById<android.widget.ImageButton>(R.id.btnFolderBack)

            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Ne yapmak istiyorsunuz?")
                .setItems(arrayOf("📓 Yeni Defter Oluştur", "📁 Yeni Klasör Oluştur")) { _, which ->
                    when (which) {
                        0 -> showCreateNotebookDialog()
                        1 -> {
                            if (rv != null && tv != null && btn != null) {
                                showCreateFolderDialog(rv, tv, btn)
                            }
                        }
                    }
                }
                .show()
        }

        // Geri butonu — klasörden ana ekrana dön
        btnBack?.setOnClickListener {
            currentFolderId = "root"
            currentFolderName = "Defterlerim"
            val tv = findViewById<android.widget.TextView>(R.id.tvHomeTitle) ?: return@setOnClickListener
            val btn = findViewById<android.widget.ImageButton>(R.id.btnFolderBack) ?: return@setOnClickListener
            val rv = findViewById<RecyclerView>(R.id.recyclerViewNotebooks) ?: return@setOnClickListener
            refreshList(rv, tv, btn)
        }

        recyclerView.layoutManager = GridLayoutManager(this, 2)
        recyclerView.adapter = adapter

    }

    private fun showCreateFolderDialog(
        recyclerView: RecyclerView,
        tvTitle: android.widget.TextView,
        btnBack: android.widget.ImageButton
    ) {
        val editText = android.widget.EditText(this).apply {
            hint = "Klasör adı (örn: Matematik)"
            setPadding(50, 40, 50, 40)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("📁 Yeni Klasör")
            .setView(editText)
            .setPositiveButton("Oluştur") { _, _ ->
                val name = editText.text.toString().trim()
                if (name.isNotEmpty()) {
                    val folder = Folder(
                        id = UUID.randomUUID().toString(),
                        name = name
                    )
                    folders.add(folder)
                    saveFolders()
                    refreshList(recyclerView, tvTitle, btnBack)
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun showNotebookOptionsDialog(
        notebook: Notebook,
        recyclerView: RecyclerView,
        tvTitle: android.widget.TextView,
        btnBack: android.widget.ImageButton
    ) {
        val options = mutableListOf("✏️ Yeniden Adlandır", "🗑️ Defteri Sil")
        if (folders.isNotEmpty()) options.add(0, "📁 Klasöre Taşı")

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(notebook.name)
            .setItems(options.toTypedArray()) { _, which ->
                val action = options[which]
                when {
                    action.contains("Klasöre Taşı") -> {
                        // Klasör listesini göster
                        val folderNames = folders.map { it.name }.toTypedArray()
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Hangi klasöre taşınsın?")
                            .setItems(folderNames) { _, fi ->
                                val targetFolder = folders[fi]
                                val idx = notebooks.indexOf(notebook)
                                if (idx != -1) {
                                    notebooks[idx] = notebook.copy(folderId = targetFolder.id)
                                    saveNotebooks()
                                    refreshList(recyclerView, tvTitle, btnBack)
                                }
                            }
                            .setNegativeButton("İptal", null)
                            .show()
                    }
                    action.contains("Adlandır") -> {
                        val et = android.widget.EditText(this).apply {
                            setText(notebook.name)
                            setPadding(50, 40, 50, 40)
                        }
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Yeni İsim")
                            .setView(et)
                            .setPositiveButton("Kaydet") { _, _ ->
                                val newName = et.text.toString().trim()
                                if (newName.isNotEmpty()) {
                                    val idx = notebooks.indexOf(notebook)
                                    if (idx != -1) {
                                        notebooks[idx] = notebook.copy(name = newName)
                                        saveNotebooks()
                                        refreshList(recyclerView, tvTitle, btnBack)
                                    }
                                }
                            }
                            .setNegativeButton("İptal", null)
                            .show()
                    }
                    action.contains("Sil") -> {
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Defteri Sil")
                            .setMessage("${notebook.name} silinsin mi? Bu işlem geri alınamaz.")
                            .setPositiveButton("Sil") { _, _ ->
                                notebooks.remove(notebook)
                                saveNotebooks()
                                refreshList(recyclerView, tvTitle, btnBack)
                            }
                            .setNegativeButton("İptal", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showFolderOptionsDialog(
        folder: Folder,
        recyclerView: RecyclerView,
        tvTitle: android.widget.TextView,
        btnBack: android.widget.ImageButton
    ) {
        val options = arrayOf("✏️ Yeniden Adlandır", "🗑️ Klasörü Sil")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val et = android.widget.EditText(this).apply {
                            setText(folder.name)
                            setPadding(50, 40, 50, 40)
                        }
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Yeni İsim")
                            .setView(et)
                            .setPositiveButton("Kaydet") { _, _ ->
                                val newName = et.text.toString().trim()
                                if (newName.isNotEmpty()) {
                                    val idx = folders.indexOf(folder)
                                    if (idx != -1) {
                                        folders[idx] = folder.copy(name = newName)
                                        saveFolders()
                                        refreshList(recyclerView, tvTitle, btnBack)
                                    }
                                }
                            }
                            .setNegativeButton("İptal", null)
                            .show()
                    }
                    1 -> {
                        val notebookCount = notebooks.count { it.folderId == folder.id }
                        val msg = if (notebookCount > 0)
                            "İçinde $notebookCount defter var. Klasör silinince defterler ana ekrana taşınır."
                        else "Bu klasör silinsin mi?"

                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Klasörü Sil")
                            .setMessage(msg)
                            .setPositiveButton("Sil") { _, _ ->
                                // İçindeki defterleri ana ekrana taşı
                                val toMove = notebooks.filter { it.folderId == folder.id }
                                toMove.forEach { nb ->
                                    val idx = notebooks.indexOf(nb)
                                    if (idx != -1) notebooks[idx] = nb.copy(folderId = "root")
                                }
                                folders.remove(folder)
                                saveFolders()
                                saveNotebooks()
                                refreshList(recyclerView, tvTitle, btnBack)
                            }
                            .setNegativeButton("İptal", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showCreateNotebookDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_new_notebook, null)

        val etName = dialogView.findViewById<EditText>(R.id.etNotebookName)
        val spinnerSize = dialogView.findViewById<Spinner>(R.id.spinnerPaperSize)
        val spinnerStyle = dialogView.findViewById<Spinner>(R.id.spinnerPaperStyle)
        val rbLandscape = dialogView.findViewById<RadioButton>(R.id.rbLandscape)
        val btnCancel = dialogView.findViewById<Button>(R.id.btnCancel)
        val btnCreate = dialogView.findViewById<Button>(R.id.btnCreate)

        val sizes = arrayOf("A4 (Standart)", "A3 (Büyük)", "A5 (Küçük)")
        val styles = arrayOf("Düz Beyaz", "Çizgili (Dar)", "Çizgili (Orta)", "Çizgili (Geniş)", "Kareli (Küçük)", "Kareli (Orta)", "Kareli (Büyük)")

        spinnerSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sizes)
        spinnerStyle.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styles)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnCreate.setOnClickListener {
            val name = etName.text.toString()
            if (name.isBlank()) {
                etName.error = "Lütfen bir isim girin"
                return@setOnClickListener
            }

            val selectedSize = when(spinnerSize.selectedItemPosition) {
                1 -> "A3"
                2 -> "A5"
                else -> "A4"
            }
            val isLandscape = rbLandscape.isChecked

            val selectedStyle = when(spinnerStyle.selectedItemPosition) {
                1 -> "LINED_SMALL"
                2 -> "LINED_MEDIUM"
                3 -> "LINED_LARGE"
                4 -> "SQUARED_SMALL"
                5 -> "SQUARED_MEDIUM"
                6 -> "SQUARED_LARGE"
                else -> "PLAIN"
            }

            val paperColorGroupId = dialogView.findViewById<android.widget.RadioGroup>(R.id.paperColorRadioGroup)?.checkedRadioButtonId
            val selectedPaperColor = when (paperColorGroupId) {
                R.id.rbYellow -> "#FFF9C4"
                R.id.rbBlack -> "#121212"
                else -> "#FFFFFF"
            }

            val newNotebook = Notebook(
                id = UUID.randomUUID().toString(),
                name = name,
                paperSize = selectedSize,
                isLandscape = isLandscape,
                paperStyle = selectedStyle,
                paperColor = selectedPaperColor,
                folderId = currentFolderId // Şu an hangi klasördeyse oraya ekle
            )

            notebooks.add(newNotebook)
            adapter.notifyItemInserted(notebooks.size - 1)
            saveNotebooks()

            val intent = Intent(this@HomeActivity, MainActivity::class.java)
            intent.putExtra("NOTEBOOK_ID", newNotebook.id)
            intent.putExtra("NOTEBOOK_NAME", newNotebook.name)
            intent.putExtra("PAPER_SIZE", newNotebook.paperSize)
            intent.putExtra("IS_LANDSCAPE", newNotebook.isLandscape)
            intent.putExtra("PAPER_STYLE", newNotebook.paperStyle)
            intent.putExtra("PAPER_COLOR", newNotebook.paperColor)
            startActivity(intent)

            dialog.dismiss()
        }

        dialog.show()
    }

    // Listeyi şu anki klasöre göre yeniler
    private fun refreshList(
        recyclerView: RecyclerView,
        tvTitle: android.widget.TextView,
        btnBack: android.widget.ImageButton
    ) {
        tvTitle.text = currentFolderName

        // Ana ekrandaysa geri butonu gizli, klasördeyse görünür
        btnBack.visibility = if (currentFolderId == "root") View.GONE else View.VISIBLE

        // Şu anki konumdaki içeriği derle
        // Önce klasörler (sadece ana ekranda), sonra defterler
        val visibleFolders = if (currentFolderId == "root") folders else mutableListOf()
        val visibleNotebooks = notebooks.filter { it.folderId == currentFolderId }.toMutableList()

        adapter = NotebookAdapter(
            visibleFolders,
            visibleNotebooks,
            onNotebookClick = { notebook ->
                val intent = Intent(this, MainActivity::class.java)
                intent.putExtra("NOTEBOOK_ID", notebook.id)
                intent.putExtra("NOTEBOOK_NAME", notebook.name)
                intent.putExtra("PAPER_SIZE", notebook.paperSize)
                intent.putExtra("IS_LANDSCAPE", notebook.isLandscape)
                intent.putExtra("PAPER_STYLE", notebook.paperStyle)
                intent.putExtra("PAPER_COLOR", notebook.paperColor)
                startActivity(intent)
            },
            onFolderClick = { folder ->
                // Klasöre gir
                currentFolderId = folder.id
                currentFolderName = folder.name
                refreshList(recyclerView, tvTitle, btnBack)
            },
            onNotebookLongClick = { notebook, position ->
                showNotebookOptionsDialog(notebook, recyclerView, tvTitle, btnBack)
            },
            onFolderLongClick = { folder, position ->
                showFolderOptionsDialog(folder, recyclerView, tvTitle, btnBack)
            }
        )
        recyclerView.layoutManager = GridLayoutManager(this, 2)
        recyclerView.adapter = adapter
    }

    private fun saveNotebooks() {
        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
        val jsonArray = JSONArray()
        for (note in notebooks) {
            val obj = JSONObject()
            obj.put("id", note.id)
            obj.put("name", note.name)
            obj.put("paperSize", note.paperSize)
            obj.put("isLandscape", note.isLandscape)
            obj.put("paperStyle", note.paperStyle)
            obj.put("paperColor", note.paperColor)
            obj.put("folderId", note.folderId)
            jsonArray.put(obj)
        }
        prefs.edit().putString("NOTEBOOKS_DATA", jsonArray.toString()).apply()
    }

    private fun saveFolders() {
        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)
        val jsonArray = JSONArray()
        for (folder in folders) {
            val obj = JSONObject()
            obj.put("id", folder.id)
            obj.put("name", folder.name)
            jsonArray.put(obj)
        }
        prefs.edit().putString("FOLDERS_DATA", jsonArray.toString()).apply()
    }
    private fun loadNotebooks() {
        notebooks.clear()
        folders.clear()
        val prefs = getSharedPreferences("MyNotesPrefs", MODE_PRIVATE)

        // Defterleri yükle
        val jsonString = prefs.getString("NOTEBOOKS_DATA", "[]")
        val jsonArray = JSONArray(jsonString)
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            notebooks.add(
                Notebook(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    paperSize = obj.getString("paperSize"),
                    isLandscape = obj.getBoolean("isLandscape"),
                    paperStyle = obj.getString("paperStyle"),
                    paperColor = if (obj.has("paperColor")) obj.getString("paperColor") else "#FFFFFF",
                    folderId = if (obj.has("folderId")) obj.getString("folderId") else "root"
                )
            )
        }

        // Klasörleri yükle
        val folderJson = prefs.getString("FOLDERS_DATA", "[]")
        val folderArray = JSONArray(folderJson)
        for (i in 0 until folderArray.length()) {
            val obj = folderArray.getJSONObject(i)
            folders.add(Folder(
                id = obj.getString("id"),
                name = obj.getString("name")
            ))
        }
    }

    override fun onResume() {
        super.onResume()
        // Defterden dönünce listeyi yenile — defter kaybolmasın
        val rv = findViewById<RecyclerView>(R.id.recyclerViewNotebooks) ?: return
        val tv = findViewById<android.widget.TextView>(R.id.tvHomeTitle) ?: return
        val btn = findViewById<android.widget.ImageButton>(R.id.btnFolderBack) ?: return
        loadNotebooks()
        refreshList(rv, tv, btn)
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    inner class NotebookAdapter(
        private val folderList: List<Folder>,
        private val notebookList: List<Notebook>,
        private val onNotebookClick: (Notebook) -> Unit,
        private val onFolderClick: (Folder) -> Unit,
        private val onNotebookLongClick: (Notebook, Int) -> Unit,
        private val onFolderLongClick: (Folder, Int) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_FOLDER = 0
        private val TYPE_NOTEBOOK = 1

        inner class NotebookVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: android.widget.TextView = view.findViewById(R.id.tvNotebookName)
        }

        inner class FolderVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: android.widget.TextView = view.findViewById(R.id.tvFolderName)
            val tvCount: android.widget.TextView = view.findViewById(R.id.tvFolderCount)
        }

        override fun getItemViewType(position: Int): Int {
            return if (position < folderList.size) TYPE_FOLDER else TYPE_NOTEBOOK
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == TYPE_FOLDER) {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_folder, parent, false)
                FolderVH(view)
            } else {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_notebook, parent, false)
                NotebookVH(view)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is FolderVH) {
                val folder = folderList[position]
                holder.tvName.text = folder.name
                val count = notebooks.count { it.folderId == folder.id }
                holder.tvCount.text = "$count defter"
                holder.itemView.setOnClickListener { onFolderClick(folder) }
                holder.itemView.setOnLongClickListener {
                    onFolderLongClick(folder, position)
                    true
                }
            } else if (holder is NotebookVH) {
                val notebook = notebookList[position - folderList.size]
                holder.tvName.text = notebook.name
                holder.itemView.setOnClickListener { onNotebookClick(notebook) }
                holder.itemView.setOnLongClickListener {
                    onNotebookLongClick(notebook, position)
                    true
                }
            }
        }

        override fun getItemCount() = folderList.size + notebookList.size
    }
}