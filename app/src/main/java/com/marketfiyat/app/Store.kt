package com.marketfiyat.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class Product(val barcode: String, var name: String, var price: Double)

data class LooseItem(
    val id: Long,
    var name: String,
    var price: Double,
    var category: String,
    var unit: String
)

/** Tüm veriler telefonda (SharedPreferences içinde JSON olarak) saklanır. */
class Store(context: Context) {

    private val prefs = context.getSharedPreferences("market_fiyat", Context.MODE_PRIVATE)
    val products = HashMap<String, Product>()
    val loose = ArrayList<LooseItem>()

    init {
        val saved = prefs.getString("data", null)
        if (saved != null) {
            try {
                parse(saved)
            } catch (e: Exception) {
                // bozuk veri: boş başla
            }
        }
    }

    fun save() {
        prefs.edit().putString("data", toJson()).apply()
    }

    fun toJson(): String {
        val root = JSONObject()
        root.put("version", 1)
        val pa = JSONArray()
        for (p in products.values) {
            pa.put(
                JSONObject()
                    .put("barcode", p.barcode)
                    .put("name", p.name)
                    .put("price", p.price)
            )
        }
        root.put("products", pa)
        val la = JSONArray()
        for (l in loose) {
            la.put(
                JSONObject()
                    .put("id", l.id)
                    .put("name", l.name)
                    .put("price", l.price)
                    .put("category", l.category)
                    .put("unit", l.unit)
            )
        }
        root.put("loose", la)
        return root.toString(2)
    }

    /** JSON'daki kayıtları mevcut verilere ekler/günceller. Okunan kayıt sayısını döner. */
    fun parse(text: String): Int {
        val root = JSONObject(text)
        var count = 0
        val pa = root.optJSONArray("products")
        if (pa != null) {
            for (i in 0 until pa.length()) {
                val o = pa.getJSONObject(i)
                val code = normalize(o.optString("barcode", ""))
                if (code.isEmpty()) continue
                products[code] = Product(code, o.optString("name", ""), o.optDouble("price", 0.0))
                count++
            }
        }
        val la = root.optJSONArray("loose")
        if (la != null) {
            for (i in 0 until la.length()) {
                val o = la.getJSONObject(i)
                val id = o.optLong("id", System.nanoTime())
                loose.removeAll { it.id == id }
                loose.add(
                    LooseItem(
                        id,
                        o.optString("name", ""),
                        o.optDouble("price", 0.0),
                        o.optString("category", CATEGORIES[0]),
                        o.optString("unit", UNITS[0])
                    )
                )
                count++
            }
        }
        return count
    }

    fun importJson(text: String): Int {
        val n = parse(text)
        save()
        return n
    }

    companion object {
        val CATEGORIES = listOf("Unlu Mamüller", "Pastalar", "Diğer")
        val UNITS = listOf("adet", "kg", "dilim", "paket")

        /** 12 haneli UPC-A kodlarını EAN-13'e çevirir, böylece aynı ürün tek kayıt olur. */
        fun normalize(raw: String): String {
            val t = raw.trim()
            return if (t.length == 12 && t.all { it.isDigit() }) "0$t" else t
        }

        /** "12,50", "12.50", "1.250,00", "₺15" gibi girişleri kabul eder. */
        fun parsePrice(input: String): Double? {
            var t = input.trim().replace("₺", "").replace(" ", "")
            if (t.isEmpty()) return null
            t = if (t.contains(',')) t.replace(".", "").replace(',', '.') else t
            val v = t.toDoubleOrNull() ?: return null
            return if (v < 0) null else v
        }

        fun priceInput(p: Double): String = String.format(Locale("tr", "TR"), "%.2f", p)
    }
}
