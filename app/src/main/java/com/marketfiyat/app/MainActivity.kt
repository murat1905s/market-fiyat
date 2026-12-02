package com.marketfiyat.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import java.text.Collator
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    data class Row(val title: String, val sub: String, val price: String)

    /** Hesaptaki bir satır. key: barkod, "L<id>" (barkodsuz) veya "M<zaman>" (elle tutar). */
    data class CartLine(
        val key: String,
        val name: String,
        val unitPrice: Double,
        val unit: String,
        var qty: Double
    ) {
        val total: Double get() = unitPrice * qty
    }

    private lateinit var store: Store

    private lateinit var scanner: DecoratedBarcodeView
    private lateinit var cartScanner: DecoratedBarcodeView
    private lateinit var pageScan: View
    private lateinit var pageCart: View
    private lateinit var pageProducts: View
    private lateinit var pageLoose: View
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var tvName: TextView
    private lateinit var tvPrice: TextView
    private lateinit var tvBarcode: TextView
    private lateinit var btnEditScanned: Button
    private lateinit var etManual: EditText

    private lateinit var etProductSearch: EditText
    private lateinit var tvProductCount: TextView
    private lateinit var productList: ListView
    private lateinit var etLooseSearch: EditText
    private lateinit var looseList: ListView

    private lateinit var tvCartTotal: TextView
    private lateinit var tvCartCount: TextView
    private lateinit var tvCartLast: TextView
    private lateinit var etPaid: EditText
    private lateinit var tvChange: TextView
    private val cart = ArrayList<CartLine>()
    private val cartAdapter by lazy { CartAdapter() }

    private val productAdapter by lazy { RowAdapter() }
    private val looseAdapter by lazy { RowAdapter() }
    private var shownProducts: List<Product> = emptyList()
    private var shownLoose: List<LooseItem> = emptyList()
    private var looseCategoryFilter: String? = null

    private var currentTab = R.id.nav_scan
    private var activityResumed = false
    private var runningScanner: DecoratedBarcodeView? = null
    private var permissionAsked = false
    private var torchOn = false
    private var dialogOpen = false
    private var lastCode = ""
    private var lastTime = 0L
    private var lastScannedBarcode: String? = null
    private var tone: ToneGenerator? = null

    private val trLocale = Locale("tr", "TR")
    private val collator: Collator = Collator.getInstance(trLocale)
    private val currency: NumberFormat = NumberFormat.getCurrencyInstance(trLocale)

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionAsked = true
            if (!granted) {
                tvName.text = "Kamera izni verilmedi"
                tvBarcode.text = "Ayarlar > Uygulamalar > Market Fiyat > İzinler'den kamerayı açın. Barkodu elle de yazabilirsiniz."
            }
            updateScannerState()
        }

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(store.toJson().toByteArray(Charsets.UTF_8))
                    }
                    toast("Yedek kaydedildi")
                } catch (e: Exception) {
                    toast("Yedek alınamadı: ${e.message}")
                }
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                try {
                    val text = contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: ""
                    val n = store.importJson(text)
                    refreshProducts()
                    refreshLoose()
                    toast("$n kayıt yüklendi")
                } catch (e: Exception) {
                    toast("Dosya okunamadı. Geçerli bir yedek dosyası seçin.")
                }
            }
        }

    // ------------------------------------------------------------------ yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = Store(this)

        pageScan = findViewById(R.id.pageScan)
        pageCart = findViewById(R.id.pageCart)
        pageProducts = findViewById(R.id.pageProducts)
        pageLoose = findViewById(R.id.pageLoose)
        bottomNav = findViewById(R.id.bottomNav)

        setupScanPage()
        setupCartPage()
        setupProductsPage()
        setupLoosePage()

        bottomNav.setOnItemSelectedListener { item ->
            switchTab(item.itemId)
            true
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != R.id.nav_scan) {
                    bottomNav.selectedItemId = R.id.nav_scan
                } else {
                    finish()
                }
            }
        })

        refreshProducts()
        refreshLoose()
        switchTab(R.id.nav_scan)
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (tabUsesCamera(currentTab) && !hasCameraPermission() && !permissionAsked) {
            permissionAsked = true
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
        updateScannerState()
    }

    override fun onPause() {
        activityResumed = false
        updateScannerState()
        super.onPause()
    }

    override fun onDestroy() {
        tone?.release()
        tone = null
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_torch -> {
                toggleTorch()
                return true
            }
            R.id.menu_export -> {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                exportLauncher.launch("market-fiyat-yedek-$date.json")
                return true
            }
            R.id.menu_import -> {
                importLauncher.launch(arrayOf("*/*"))
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    // ------------------------------------------------------------------ sekmeler

    private fun switchTab(id: Int) {
        currentTab = id
        pageScan.visibility = if (id == R.id.nav_scan) View.VISIBLE else View.GONE
        pageCart.visibility = if (id == R.id.nav_cart) View.VISIBLE else View.GONE
        pageProducts.visibility = if (id == R.id.nav_products) View.VISIBLE else View.GONE
        pageLoose.visibility = if (id == R.id.nav_loose) View.VISIBLE else View.GONE
        supportActionBar?.title = when (id) {
            R.id.nav_products -> "Barkodlu Ürünler"
            R.id.nav_loose -> "Barkodsuz Ürünler"
            R.id.nav_cart -> "Hesap"
            else -> getString(R.string.app_name)
        }
        hideKeyboard()
        if (tabUsesCamera(id) && activityResumed && !hasCameraPermission() && !permissionAsked) {
            permissionAsked = true
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
        updateScannerState()
    }

    // ------------------------------------------------------------------ tarayıcı

    private fun setupScanPage() {
        scanner = findViewById(R.id.scanner)
        tvName = findViewById(R.id.tvName)
        tvPrice = findViewById(R.id.tvPrice)
        tvBarcode = findViewById(R.id.tvBarcode)
        btnEditScanned = findViewById(R.id.btnEditScanned)
        etManual = findViewById(R.id.etManual)

        setupScanner(scanner)

        btnEditScanned.setOnClickListener {
            val code = lastScannedBarcode
            if (code != null) showProductDialog(store.products[code], code)
        }
        findViewById<Button>(R.id.btnManual).setOnClickListener { manualLookup() }
        etManual.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                manualLookup()
                true
            } else {
                false
            }
        }
    }

    private fun setupScanner(view: DecoratedBarcodeView) {
        val formats = listOf(
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39,
            BarcodeFormat.ITF, BarcodeFormat.QR_CODE
        )
        view.barcodeView.setDecoderFactory(DefaultDecoderFactory(formats))
        view.setStatusText("")
        view.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                val text = result.text
                if (text != null) onScanned(text)
            }

            override fun possibleResultPoints(resultPoints: List<ResultPoint>) {}
        })
    }

    private fun tabUsesCamera(id: Int): Boolean = id == R.id.nav_scan || id == R.id.nav_cart

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun updateScannerState() {
        val wanted: DecoratedBarcodeView? =
            if (!activityResumed || !hasCameraPermission()) null
            else when (currentTab) {
                R.id.nav_scan -> scanner
                R.id.nav_cart -> cartScanner
                else -> null
            }
        if (wanted === runningScanner) return
        runningScanner?.pause()
        torchOn = false
        wanted?.resume()
        runningScanner = wanted
    }

    private fun toggleTorch() {
        val active = runningScanner
        if (active == null) {
            toast("Fener sadece kamera açıkken çalışır")
            return
        }
        torchOn = !torchOn
        if (torchOn) active.setTorchOn() else active.setTorchOff()
    }

    private fun manualLookup() {
        val code = Store.normalize(etManual.text.toString())
        if (code.isEmpty()) return
        hideKeyboard()
        etManual.setText("")
        showScanResult(code)
    }

    private fun onScanned(raw: String) {
        if (dialogOpen) return
        val code = Store.normalize(raw)
        val now = System.currentTimeMillis()
        // Hesap ekranında aynı ürün art arda okutulabilsin diye bekleme süresi kısa
        val wait = if (currentTab == R.id.nav_cart) 1500 else 2500
        if (code == lastCode && now - lastTime < wait) return
        lastCode = code
        lastTime = now
        beep()
        if (currentTab == R.id.nav_cart) cartScanned(code) else showScanResult(code)
    }

    private fun showScanResult(code: String) {
        val known = updateResultCard(code)
        if (!known) showProductDialog(null, code)
    }

    /** Sonuç kartını günceller; ürün kayıtlıysa true döner. */
    private fun updateResultCard(code: String): Boolean {
        lastScannedBarcode = code
        tvBarcode.text = "Barkod: $code"
        val p = store.products[code]
        btnEditScanned.visibility = View.VISIBLE
        return if (p != null) {
            tvName.text = p.name
            tvPrice.text = fmt(p.price)
            tvPrice.setTextColor(ContextCompat.getColor(this, R.color.primary))
            btnEditScanned.text = "Fiyatı / adı düzenle"
            true
        } else {
            tvName.text = "Kayıtlı olmayan ürün"
            tvPrice.text = "—"
            tvPrice.setTextColor(ContextCompat.getColor(this, R.color.accent))
            btnEditScanned.text = "Bu ürünü tanıt"
            false
        }
    }

    private fun beep() {
        try {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        } catch (e: Exception) {
            // ses yoksa önemli değil
        }
        (runningScanner ?: scanner).performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ------------------------------------------------------------------ barkodlu ürünler

    private fun setupProductsPage() {
        etProductSearch = findViewById(R.id.etProductSearch)
        tvProductCount = findViewById(R.id.tvProductCount)
        productList = findViewById(R.id.productList)
        productList.adapter = productAdapter
        productList.emptyView = findViewById(R.id.productEmpty)
        etProductSearch.doAfterTextChanged { refreshProducts() }
        findViewById<Button>(R.id.btnAddProduct).setOnClickListener { showProductDialog(null, null) }
        productList.setOnItemClickListener { _, _, position, _ ->
            val p = shownProducts.getOrNull(position)
            if (p != null) showProductDialog(p, p.barcode)
        }
        productList.setOnItemLongClickListener { _, _, position, _ ->
            val p = shownProducts.getOrNull(position)
            if (p != null) confirmDelete(p.name) { deleteProduct(p) }
            true
        }
    }

    private fun refreshProducts() {
        val q = etProductSearch.text.toString().trim().lowercase(trLocale)
        shownProducts = store.products.values
            .filter { q.isEmpty() || it.name.lowercase(trLocale).contains(q) || it.barcode.contains(q) }
            .sortedWith(Comparator { a, b -> collator.compare(a.name, b.name) })
        productAdapter.rows = shownProducts.map { Row(it.name, it.barcode, fmt(it.price)) }
        productAdapter.notifyDataSetChanged()
        tvProductCount.text = if (q.isEmpty()) {
            "${store.products.size} ürün kayıtlı"
        } else {
            "${shownProducts.size} / ${store.products.size} ürün"
        }
    }

    private fun deleteProduct(p: Product) {
        store.products.remove(p.barcode)
        store.save()
        refreshProducts()
        if (lastScannedBarcode == p.barcode) updateResultCard(p.barcode)
        toast("Silindi: ${p.name}")
    }

    private fun showProductDialog(
        existing: Product?,
        presetBarcode: String?,
        onSaved: ((Product) -> Unit)? = null
    ) {
        val v = layoutInflater.inflate(R.layout.dialog_item, null)
        val etBarcode = v.findViewById<EditText>(R.id.etBarcode)
        val etName = v.findViewById<EditText>(R.id.etName)
        val etPrice = v.findViewById<EditText>(R.id.etPrice)

        val startCode = existing?.barcode ?: presetBarcode ?: ""
        etBarcode.setText(startCode)
        if (startCode.isNotEmpty()) etBarcode.isEnabled = false
        if (existing != null) {
            etName.setText(existing.name)
            etPrice.setText(Store.priceInput(existing.price))
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Yeni ürün tanıt" else "Ürünü düzenle")
            .setView(v)
            .setPositiveButton("Kaydet", null)
            .setNegativeButton("İptal", null)
        if (existing != null) builder.setNeutralButton("Sil", null)
        val dialog = builder.create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val saved = saveProduct(etBarcode, etName, etPrice)
                if (saved != null) {
                    dialog.dismiss()
                    onSaved?.invoke(saved)
                }
            }
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    confirmDelete(existing.name) {
                        deleteProduct(existing)
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            dialogOpen = false
            lastTime = System.currentTimeMillis()
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialogOpen = true
        dialog.show()
        if (startCode.isEmpty()) etBarcode.requestFocus() else etName.requestFocus()
    }

    private fun saveProduct(etBarcode: EditText, etName: EditText, etPrice: EditText): Product? {
        val code = Store.normalize(etBarcode.text.toString())
        val name = etName.text.toString().trim()
        val price = Store.parsePrice(etPrice.text.toString())
        if (code.isEmpty()) {
            etBarcode.error = "Barkod gerekli"
            return null
        }
        if (name.isEmpty()) {
            etName.error = "Ürün adı gerekli"
            return null
        }
        if (price == null) {
            etPrice.error = "Geçerli bir fiyat girin (örn. 24,90)"
            return null
        }
        val product = Product(code, name, price)
        store.products[code] = product
        store.save()
        refreshProducts()
        if (currentTab == R.id.nav_scan) updateResultCard(code)
        toast("Kaydedildi: $name — ${fmt(price)}")
        return product
    }

    // ------------------------------------------------------------------ barkodsuz ürünler

    private fun setupLoosePage() {
        etLooseSearch = findViewById(R.id.etLooseSearch)
        looseList = findViewById(R.id.looseList)
        looseList.adapter = looseAdapter
        looseList.emptyView = findViewById(R.id.looseEmpty)
        etLooseSearch.doAfterTextChanged { refreshLoose() }
        findViewById<Button>(R.id.btnAddLoose).setOnClickListener { showLooseDialog(null) }

        findViewById<MaterialButtonToggleGroup>(R.id.looseFilter)
            .addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (isChecked) {
                    looseCategoryFilter = when (checkedId) {
                        R.id.fBakery -> Store.CATEGORIES[0]
                        R.id.fCake -> Store.CATEGORIES[1]
                        R.id.fOther -> Store.CATEGORIES[2]
                        else -> null
                    }
                    refreshLoose()
                }
            }

        looseList.setOnItemClickListener { _, _, position, _ ->
            val item = shownLoose.getOrNull(position)
            if (item != null) showLooseDialog(item)
        }
        looseList.setOnItemLongClickListener { _, _, position, _ ->
            val item = shownLoose.getOrNull(position)
            if (item != null) confirmDelete(item.name) { deleteLoose(item) }
            true
        }
    }

    private fun categoryOrder(c: String): Int {
        val i = Store.CATEGORIES.indexOf(c)
        return if (i < 0) 99 else i
    }

    private fun refreshLoose() {
        val q = etLooseSearch.text.toString().trim().lowercase(trLocale)
        val filter = looseCategoryFilter
        shownLoose = store.loose
            .filter { (filter == null || it.category == filter) && (q.isEmpty() || it.name.lowercase(trLocale).contains(q)) }
            .sortedWith(Comparator { a, b ->
                val c = categoryOrder(a.category) - categoryOrder(b.category)
                if (c != 0) c else collator.compare(a.name, b.name)
            })
        looseAdapter.rows = shownLoose.map {
            Row(it.name, "${it.category} · ${it.unit} fiyatı", fmt(it.price))
        }
        looseAdapter.notifyDataSetChanged()
    }

    private fun deleteLoose(item: LooseItem) {
        store.loose.removeAll { it.id == item.id }
        store.save()
        refreshLoose()
        toast("Silindi: ${item.name}")
    }

    private fun showLooseDialog(existing: LooseItem?) {
        val v = layoutInflater.inflate(R.layout.dialog_item, null)
        v.findViewById<View>(R.id.tilBarcode).visibility = View.GONE
        v.findViewById<View>(R.id.looseExtras).visibility = View.VISIBLE
        val etName = v.findViewById<EditText>(R.id.etName)
        val etPrice = v.findViewById<EditText>(R.id.etPrice)
        val spCategory = v.findViewById<Spinner>(R.id.spCategory)
        val spUnit = v.findViewById<Spinner>(R.id.spUnit)

        spCategory.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Store.CATEGORIES)
        spUnit.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Store.UNITS)

        val startCategory = existing?.category ?: looseCategoryFilter ?: Store.CATEGORIES[0]
        spCategory.setSelection(Store.CATEGORIES.indexOf(startCategory).coerceAtLeast(0))
        spUnit.setSelection(Store.UNITS.indexOf(existing?.unit ?: Store.UNITS[0]).coerceAtLeast(0))
        if (existing != null) {
            etName.setText(existing.name)
            etPrice.setText(Store.priceInput(existing.price))
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Barkodsuz ürün ekle" else "Düzenle")
            .setView(v)
            .setPositiveButton("Kaydet", null)
            .setNegativeButton("İptal", null)
        if (existing != null) builder.setNeutralButton("Sil", null)
        val dialog = builder.create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val ok = saveLoose(
                    existing, etName, etPrice,
                    Store.CATEGORIES[spCategory.selectedItemPosition.coerceAtLeast(0)],
                    Store.UNITS[spUnit.selectedItemPosition.coerceAtLeast(0)]
                )
                if (ok) dialog.dismiss()
            }
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    confirmDelete(existing.name) {
                        deleteLoose(existing)
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        etName.requestFocus()
    }

    private fun saveLoose(
        existing: LooseItem?,
        etName: EditText,
        etPrice: EditText,
        category: String,
        unit: String
    ): Boolean {
        val name = etName.text.toString().trim()
        val price = Store.parsePrice(etPrice.text.toString())
        if (name.isEmpty()) {
            etName.error = "Ad gerekli"
            return false
        }
        if (price == null) {
            etPrice.error = "Geçerli bir fiyat girin (örn. 15 veya 450,00)"
            return false
        }
        if (existing != null) {
            existing.name = name
            existing.price = price
            existing.category = category
            existing.unit = unit
        } else {
            store.loose.add(LooseItem(System.currentTimeMillis(), name, price, category, unit))
        }
        store.save()
        refreshLoose()
        toast("Kaydedildi: $name — ${fmt(price)}")
        return true
    }

    // ------------------------------------------------------------------ hesap (sepet)

    private fun setupCartPage() {
        cartScanner = findViewById(R.id.cartScanner)
        setupScanner(cartScanner)
        tvCartTotal = findViewById(R.id.tvCartTotal)
        tvCartCount = findViewById(R.id.tvCartCount)
        tvCartLast = findViewById(R.id.tvCartLast)
        etPaid = findViewById(R.id.etPaid)
        tvChange = findViewById(R.id.tvChange)

        val list = findViewById<ListView>(R.id.cartList)
        list.adapter = cartAdapter
        list.emptyView = findViewById(R.id.cartEmpty)
        list.setOnItemClickListener { _, _, position, _ ->
            cart.getOrNull(position)?.let { showQtyDialog(it) }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            cart.getOrNull(position)?.let { removeCartLine(it) }
            true
        }

        findViewById<Button>(R.id.btnCartLoose).setOnClickListener { pickLooseForCart() }
        findViewById<Button>(R.id.btnCartAmount).setOnClickListener { addManualAmount() }
        findViewById<Button>(R.id.btnCartClear).setOnClickListener {
            if (cart.isEmpty()) {
                clearCart()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Yeni hesap")
                    .setMessage("Sepetteki ${cart.size} kalem temizlensin mi?")
                    .setPositiveButton("Temizle") { _, _ -> clearCart() }
                    .setNegativeButton("Vazgeç", null)
                    .show()
            }
        }
        etPaid.doAfterTextChanged { updateCartTotals() }
        updateCartTotals()
    }

    private fun cartScanned(code: String) {
        val p = store.products[code]
        if (p != null) {
            addToCart(p.barcode, p.name, p.price, "adet", 1.0)
        } else {
            tvCartLast.text = "Kayıtlı olmayan barkod: $code"
            showProductDialog(null, code) { saved ->
                addToCart(saved.barcode, saved.name, saved.price, "adet", 1.0)
            }
        }
    }

    private fun addToCart(key: String, name: String, unitPrice: Double, unit: String, qty: Double) {
        val existing = cart.firstOrNull { it.key == key }
        val line = if (existing != null) {
            existing.qty += qty
            cart.remove(existing)
            existing
        } else {
            CartLine(key, name, unitPrice, unit, qty)
        }
        cart.add(0, line) // son eklenen en üstte
        tvCartLast.text = "+ ${fmtQty(qty, unit)} $name  ${fmt(unitPrice * qty)}"
        refreshCart()
    }

    private fun removeCartLine(line: CartLine) {
        cart.remove(line)
        tvCartLast.text = "Çıkarıldı: ${line.name}"
        refreshCart()
    }

    private fun clearCart() {
        cart.clear()
        etPaid.setText("")
        tvCartLast.text = "Yeni hesap. Barkodları okutun."
        refreshCart()
    }

    private fun refreshCart() {
        cartAdapter.notifyDataSetChanged()
        updateCartTotals()
    }

    private fun cartTotal(): Double = cart.sumOf { it.total }

    private fun updateCartTotals() {
        val total = cartTotal()
        tvCartTotal.text = fmt(total)
        val pieces = cart.sumOf { if (it.unit == "kg") 1.0 else it.qty }
        tvCartCount.text = "${cart.size} kalem · ${fmtNumber(pieces)} ürün"
        val paid = Store.parsePrice(etPaid.text.toString())
        tvChange.text = when {
            paid == null -> ""
            paid + 0.001 >= total -> "Para üstü: ${fmt(paid - total)}"
            else -> "Eksik: ${fmt(total - paid)}"
        }
    }

    private fun pickLooseForCart() {
        if (store.loose.isEmpty()) {
            toast("Önce Barkodsuz sekmesinden ürün ekleyin")
            return
        }
        val items = store.loose.sortedWith(Comparator { a, b ->
            val c = categoryOrder(a.category) - categoryOrder(b.category)
            if (c != 0) c else collator.compare(a.name, b.name)
        })
        val labels = items.map { "${it.name}  —  ${fmt(it.price)} / ${it.unit}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Barkodsuz ürün seç")
            .setItems(labels) { _, which ->
                val item = items[which]
                if (item.unit == "kg") {
                    askNumber("${item.name} — kaç kg?", "örn. 0,5 veya 1,25", "") { kg ->
                        addToCart("L${item.id}", item.name, item.price, item.unit, kg)
                    }
                } else {
                    addToCart("L${item.id}", item.name, item.price, item.unit, 1.0)
                }
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun addManualAmount() {
        askNumber("Tutar ekle", "Tutar (₺)", "") { amount ->
            addToCart("M${System.currentTimeMillis()}", "Diğer tutar", amount, "adet", 1.0)
        }
    }

    private fun showQtyDialog(line: CartLine) {
        val title = "${line.name} — ${if (line.unit == "kg") "kaç kg?" else "adet"}"
        askNumber(title, "Miktar (0 = çıkar)", fmtNumber(line.qty)) { q ->
            if (q <= 0.0) {
                removeCartLine(line)
            } else {
                line.qty = q
                refreshCart()
            }
        }
    }

    private fun changeQty(line: CartLine, delta: Int) {
        val step = if (line.unit == "kg") 0.1 else 1.0
        val q = Math.round((line.qty + delta * step) * 1000.0) / 1000.0
        if (q <= 0.0) removeCartLine(line) else {
            line.qty = q
            refreshCart()
        }
    }

    /** Sayı soran küçük pencere; 0 dahil geçerli sayıyı onOk'a verir. */
    private fun askNumber(title: String, hint: String, start: String, onOk: (Double) -> Unit) {
        val et = EditText(this)
        et.inputType = android.text.InputType.TYPE_CLASS_NUMBER or
            android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        et.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,")
        et.hint = hint
        et.setText(start)
        et.setSelectAllOnFocus(true)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(et)

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Tamam", null)
            .setNegativeButton("Vazgeç", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = Store.parsePrice(et.text.toString())
                if (v == null) {
                    et.error = "Geçerli bir sayı girin"
                } else {
                    dialog.dismiss()
                    onOk(v)
                }
            }
        }
        dialog.setOnDismissListener {
            dialogOpen = false
            lastTime = System.currentTimeMillis()
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialogOpen = true
        dialog.show()
        et.requestFocus()
    }

    private fun fmtNumber(v: Double): String {
        return if (v == Math.floor(v)) v.toLong().toString()
        else String.format(trLocale, "%.3f", v).trimEnd('0').trimEnd(',')
    }

    private fun fmtQty(q: Double, unit: String): String =
        if (unit == "adet") "${fmtNumber(q)}×" else "${fmtNumber(q)} $unit"

    inner class CartAdapter : BaseAdapter() {
        override fun getCount(): Int = cart.size
        override fun getItem(position: Int): Any = cart[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.cart_row, parent, false)
            val line = cart[position]
            v.findViewById<TextView>(R.id.cartName).text = line.name
            v.findViewById<TextView>(R.id.cartDetail).text =
                if (line.unit == "adet") "${fmtNumber(line.qty)} × ${fmt(line.unitPrice)}"
                else "${fmtNumber(line.qty)} ${line.unit} × ${fmt(line.unitPrice)}"
            v.findViewById<TextView>(R.id.cartLineTotal).text = fmt(line.total)
            v.findViewById<View>(R.id.cartMinus).setOnClickListener { changeQty(line, -1) }
            v.findViewById<View>(R.id.cartPlus).setOnClickListener { changeQty(line, +1) }
            return v
        }
    }

    // ------------------------------------------------------------------ yardımcılar

    private fun confirmDelete(name: String, onConfirm: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Silinsin mi?")
            .setMessage("\"$name\" kalıcı olarak silinecek.")
            .setPositiveButton("Sil") { _, _ -> onConfirm() }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun fmt(price: Double): String = currency.format(price)

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    inner class RowAdapter : BaseAdapter() {
        var rows: List<Row> = emptyList()

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_row, parent, false)
            val r = rows[position]
            v.findViewById<TextView>(R.id.rowTitle).text = r.title
            v.findViewById<TextView>(R.id.rowSub).text = r.sub
            v.findViewById<TextView>(R.id.rowPrice).text = r.price
            return v
        }
    }
}
