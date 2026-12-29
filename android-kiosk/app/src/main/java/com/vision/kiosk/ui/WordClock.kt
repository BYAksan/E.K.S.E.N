package com.vision.kiosk.ui

/** Kelime Saati'nin saf kısmı: saati Türkçe okur ve harf tablosuna yerleştirir. */
object WordClock {
    private val NOM = listOf("BİR", "İKİ", "ÜÇ", "DÖRT", "BEŞ", "ALTI", "YEDİ", "SEKİZ", "DOKUZ", "ON")
    private val ACC = listOf("BİRİ", "İKİYİ", "ÜÇÜ", "DÖRDÜ", "BEŞİ", "ALTIYI", "YEDİYİ", "SEKİZİ", "DOKUZU", "ONU")
    private val DAT = listOf("BİRE", "İKİYE", "ÜÇE", "DÖRDE", "BEŞE", "ALTIYA", "YEDİYE", "SEKİZE", "DOKUZA", "ONA")
    private val FILLER = listOf(
        "SAATBİRAZON", "İKİÜÇDÖRTAL", "BEŞİYEDİSEK", "DOKUZUBUÇUK", "ÇEYREKYİRMİ", "ONSEKİZGEÇE"
    )

    data class Word(val row: Int, val column: Int, val text: String)

    /** Okunuş sırasıyla yanan kelimeler; satır başına bir tane (ilk satırda iki olabilir). */
    fun words(hour: Int, minute: Int): List<Word> {
        val past = minute in 1..29
        val to = minute > 30
        val spoken = ((if (to) hour + 1 else hour) + 11) % 12 + 1
        val forms = if (past) ACC else if (to) DAT else NOM
        val count = if (to) 60 - minute else minute
        val result = mutableListOf(Word(0, 0, "SAAT"))
        if (spoken > 10) result += Word(0, 7, "ON")
        result += Word(1, 2, forms[(if (spoken > 10) spoken - 10 else spoken) - 1])
        if (minute == 0) return result
        if (minute == 30) return result + Word(2, 4, "BUÇUK")
        if (count == 15) {
            result += Word(2, 4, "ÇEYREK")
        } else {
            if (count >= 20) result += Word(2, 4, "YİRMİ") else if (count >= 10) result += Word(2, 4, "ON")
            if (count % 10 != 0) result += Word(3, 1, NOM[count % 10 - 1])
        }
        result += Word(4, 6, if (past) "GEÇE" else "VAR")
        return result
    }

    /** 6 x 11 tablo: kelimeler dolgu harflerinin üstüne yazılır. */
    fun grid(words: List<Word>): List<String> {
        val rows = FILLER.map { StringBuilder(it) }
        for (word in words) rows[word.row].replace(word.column, word.column + word.text.length, word.text)
        return rows.map { it.toString() }
    }
}
