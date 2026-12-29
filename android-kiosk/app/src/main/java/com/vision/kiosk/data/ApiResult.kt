package com.vision.kiosk.data

/**
 * Ağ çağrılarının tek tip güvenli sonucu. Hiçbir suspend metot
 * yakalanmamış exception fırlatmaz; her hata bu sınıfla sarmalanır.
 */
sealed class ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>()

    /** Sunucuya ulaşılamadı / adres geçersiz / ağ yok. */
    data class Offline(val reason: String) : ApiResult<Nothing>()

    /** Sunucu yanıt verdi ama HTTP hata kodu döndü (401, 500 vb.). */
    data class Error(val code: Int, val message: String) : ApiResult<Nothing>()
}
