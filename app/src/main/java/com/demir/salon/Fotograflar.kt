package com.demir.salon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.math.max

/** Telefondan gelen kendi fotoğrafların. TV'nin hafızasında durur; güncellemede silinmez, yedeğe ve internete gitmez. */
object Fotograflar {
    const val TAVAN = 300

    private fun klasor(ctx: Context) = File(ctx.noBackupFilesDir, "foto").apply { mkdirs() }

    /** Eskiden yeniye. */
    fun hepsi(ctx: Context): List<File> =
        klasor(ctx).listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.name }

    fun bul(ctx: Context, ad: String): File? = hepsi(ctx).firstOrNull { it.name == ad }

    fun gecici(ctx: Context) = File.createTempFile("gelen", ".yarim", klasor(ctx))

    /** Kapanan bağlantılardan kalan yarımlar. */
    fun yarimlariSil(ctx: Context) {
        klasor(ctx).listFiles { f -> f.extension == "yarim" }?.forEach { it.delete() }
    }

    @Synchronized
    fun ekle(ctx: Context, gelen: File): File {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(gelen.path, o)
        if (o.outWidth < 200 || o.outHeight < 200) throw IOException("resim değil ya da çok küçük")
        val ad = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
        val f = File(klasor(ctx), "$ad-${(0..0xFFFF).random().toString(16)}.jpg")
        if (!gelen.renameTo(f)) throw IOException("kaydedilemedi")
        return f
    }

    fun kucuk(f: File, boy: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var ornek = 1
        while (max(o.outWidth, o.outHeight) / (ornek * 2) >= boy) ornek *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = ornek })
    }

    fun eserler(ctx: Context): List<Eser> = hepsi(ctx).mapIndexedNotNull { i, f ->
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) null else Eser("Fotoğraf ${i + 1}", "", "", "foto", o.outWidth, o.outHeight, dosya = f)
    }
}

/**
 * Telefonun fotoğraf attığı küçük yerel sunucu. Sadece "Fotoğraf ekle" kutusu açıkken çalışır; adresi her açılışta
 * değişir ve yalnız QR'da yazar, bilmeyen 404 görür. Sadece ev ağından gelen bağlantıya cevap verir.
 */
class FotoSunucu(ctx0: Context, private val duvar: Eser?, private val geldi: (File) -> Unit) {
    private val ctx = ctx0.applicationContext
    private val soket = ServerSocket(0)
    private val isciler = Executors.newFixedThreadPool(8)
    private val anahtar = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    @Volatile private var acik = true

    /** TV'nin ev ağındaki adresi yoksa null. */
    val adres: String? = evAdresi()?.let { "http://$it:${soket.localPort}/$anahtar" }

    init {
        Fotograflar.yarimlariSil(ctx)
        Thread({
            while (acik) {
                val s = runCatching { soket.accept() }.getOrNull() ?: break
                runCatching { isciler.execute { s.use { runCatching { karsila(it) }.onFailure { h -> Log.w("Salon", "fotoğraf isteği", h) } } } }
                    .onFailure { s.close() }
            }
        }, "foto-sunucu").start()
    }

    fun kapat() {
        acik = false
        runCatching { soket.close() }
        // Yolda olan fotoğraf bitsin; yenisi alınmaz.
        isciler.shutdown()
    }

    private fun evAdresi(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun karsila(s: Socket) {
        val kim = s.inetAddress
        if (!kim.isSiteLocalAddress && !kim.isLoopbackAddress) return
        s.soTimeout = 20_000
        val g = s.getInputStream().buffered(64 * 1024)
        val ilk = satir(g).split(' ')
        if (ilk.size < 2) return
        var boy = 0L
        var satirSayisi = 0
        while (true) {
            val b = satir(g)
            if (b.isEmpty()) break
            if (++satirSayisi > 60) return
            if (b.startsWith("content-length:", true)) boy = b.substringAfter(':').trim().toLongOrNull() ?: 0
        }
        val yol = ilk[1].substringBefore('?').trim('/').split('/')
        if (yol[0] != anahtar) return cevap(s, 404, "text/plain", "yok".toByteArray())
        val is_ = yol.getOrElse(1) { "" }
        val ad = yol.getOrElse(2) { "" }
        when {
            ilk[0] == "GET" && is_ == "" ->
                cevap(s, 200, "text/html; charset=utf-8", ctx.assets.open("foto.html").use { it.readBytes() }
                    .toString(Charsets.UTF_8).replace("{{kok}}", "/$anahtar").toByteArray())
            ilk[0] == "GET" && is_ == "yazi" && ad in YAZILAR ->
                cevap(s, 200, "font/ttf", ctx.assets.open("fonts/$ad").use { it.readBytes() }, saklansin = true)
            // Sayfanın arkasında TV'de o an duran tablo görünür.
            ilk[0] == "GET" && is_ == "duvar" -> {
                val b = duvar?.let { Koleksiyon.bitmap(ctx, it, 1280) } ?: return cevap(s, 404, "text/plain", ByteArray(0))
                val c = ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, 80, c)
                cevap(s, 200, "image/jpeg", c.toByteArray(), saklansin = true)
            }
            ilk[0] == "GET" && is_ == "liste" ->
                cevap(s, 200, "application/json", Fotograflar.hepsi(ctx).reversed().joinToString(",", "[", "]") { "\"${it.name}\"" }.toByteArray())
            ilk[0] == "GET" && is_ == "resim" -> {
                val b = Fotograflar.bul(ctx, ad)?.let { Fotograflar.kucuk(it, 480) } ?: return cevap(s, 404, "text/plain", ByteArray(0))
                val c = ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, 82, c)
                cevap(s, 200, "image/jpeg", c.toByteArray(), saklansin = true)
            }
            ilk[0] == "POST" && is_ == "ekle" -> al(s, g, boy)
            ilk[0] == "POST" && is_ == "sil" -> {
                val tamam = Fotograflar.bul(ctx, ad)?.delete() == true
                cevap(s, if (tamam) 200 else 404, "text/plain", ByteArray(0))
            }
            else -> cevap(s, 404, "text/plain", ByteArray(0))
        }
    }

    private fun al(s: Socket, g: InputStream, boy: Long) {
        if (!acik) return
        if (boy !in 1..EN_BUYUK) return cevap(s, 413, "text/plain", "Fotoğraf çok büyük".toByteArray())
        if (Fotograflar.hepsi(ctx).size >= Fotograflar.TAVAN) return cevap(s, 409, "text/plain", "TV'de yer kalmadı, önce birkaçını kaldır".toByteArray())
        val f = Fotograflar.gecici(ctx)
        try {
            f.outputStream().use { c ->
                val b = ByteArray(64 * 1024)
                var kalan = boy
                while (kalan > 0) {
                    val n = g.read(b, 0, minOf(b.size.toLong(), kalan).toInt())
                    if (n < 0) throw IOException("yarım geldi")
                    c.write(b, 0, n)
                    kalan -= n
                }
            }
            val eklenen = try { Fotograflar.ekle(ctx, f) } catch (e: IOException) {
                Log.w("Salon", "fotoğraf alınmadı", e)
                return cevap(s, 415, "text/plain", "Bu dosya açılamadı".toByteArray())
            }
            cevap(s, 200, "text/plain", eklenen.name.toByteArray())
            geldi(eklenen)
        } finally {
            f.delete()
        }
    }

    /** İstek satırı ve başlıklar; sonu gelmeyen satır belleği doldurmasın. */
    private fun satir(g: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val x = g.read()
            if (x < 0 || x == '\n'.code) break
            if (x != '\r'.code) b.write(x)
            if (b.size() > 8192) throw IOException("satır çok uzun")
        }
        return b.toString("ISO-8859-1")
    }

    private fun cevap(s: Socket, kod: Int, tur: String, govde: ByteArray, saklansin: Boolean = false) {
        s.getOutputStream().apply {
            write(("HTTP/1.1 $kod .\r\nContent-Type: $tur\r\nContent-Length: ${govde.size}\r\nConnection: close\r\n" +
                "Cache-Control: ${if (saklansin) "private, max-age=3600" else "no-store"}\r\n" +
                "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n\r\n").toByteArray())
            write(govde)
            flush()
        }
    }

    private companion object {
        const val EN_BUYUK = 25_000_000L
        val YAZILAR = setOf("instrument_serif.ttf", "manrope.ttf")
    }
}
