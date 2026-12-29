package com.vision.kiosk.data

import android.content.Context

data class District(val name: String, val latitude: Double, val longitude: Double)

data class Province(val name: String, val districts: List<District>)

data class Place(val province: Province, val district: District) {
    /** Ekranda görünecek ad: merkez ilçede il adı yazılır. */
    val label: String get() = if (district.name == "Merkez") province.name else district.name
}

/** Cihazdaki il/ilçe listesi (assets/tr_konum.tsv: il, ilçe, enlem, boylam). Veri: GeoNames, CC BY 4.0. */
object Locations {
    private const val ASSET = "tr_konum.tsv"
    private const val MAX_RESULTS = 24
    private var cached: List<Province>? = null

    fun load(context: Context): List<Province> = cached ?: try {
        parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }
    } catch (_: java.io.IOException) {
        emptyList()
    }

    fun parse(tsv: String): List<Province> {
        val byProvince = LinkedHashMap<String, MutableList<District>>()
        for (line in tsv.lineSequence()) {
            val cells = line.split('\t')
            if (cells.size < 4) continue
            val latitude = cells[2].toDoubleOrNull() ?: continue
            val longitude = cells[3].toDoubleOrNull() ?: continue
            byProvince.getOrPut(cells[0]) { mutableListOf() }.add(District(cells[1], latitude, longitude))
        }
        return byProvince.map { (name, districts) -> Province(name, districts) }
    }

    /** İlçe ya da il adında arar; İ/I ve Türkçe harf farkı gözetmez. */
    fun search(provinces: List<Province>, query: String): List<Place> {
        val wanted = BistList.fold(query)
        if (wanted.length < 2) return emptyList()
        return provinces.asSequence()
            .flatMap { province -> province.districts.asSequence().map { Place(province, it) } }
            .filter {
                BistList.fold(it.district.name).contains(wanted) || BistList.fold(it.province.name).contains(wanted)
            }
            .sortedBy { !BistList.fold(it.label).startsWith(wanted) }
            .take(MAX_RESULTS)
            .toList()
    }
}
