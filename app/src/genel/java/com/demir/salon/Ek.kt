package com.demir.salon

import android.content.Context
import org.json.JSONArray
import java.io.File

/** Sürüme özel parçaların boş hâli: sabit konum yok, ek eser yok, ek satır yok, başka uygulamanın ekranı okunmaz. */
object Ek {
    val VARSAYILAN_KONUM: Konum? = null
    const val SERGI_YAZISI = "Tablolar ve uzay fotoğrafları sırayla gelir. Saat ve hava köşede yazar."
    val AYRI_SATIRLI: Set<String> = emptySet()
    val EKRANDAN_OKUNAN: Set<String> = emptySet()

    /** GitHub yayınında bu çeşidin paketi. */
    const val YAYIN_DOSYASI = "BerkOS.apk"

    /** İnen paketi kurulabilir APK'ya çevirir; burada zaten APK. */
    fun paketiAc(f: File) {}

    fun koleksiyon(ctx: Context): JSONArray = JSONArray()

    fun raflar(ctx: Context, yuklu: Set<String>, sadeceOnbellek: Boolean): List<Raf> = emptyList()

    fun siraDuzelt(sira: MutableList<String>) {}

    fun detayAc(ctx: Context, x: Izlenen): Boolean = false

    fun pencereOlayi(s: EvTusuServisi, paket: String): Boolean = false
}
