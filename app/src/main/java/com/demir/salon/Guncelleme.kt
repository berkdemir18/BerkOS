package com.demir.salon

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Yeni sürüm var mı: GitHub'daki son yayına günde en fazla bir kez bakılır (commit'e değil, yayınlanan sürüme).
 * Aynı yayında BerkOS ve Radyo birlikte durur; TV'de kurulu olan hangisi eskiyse o güncellenir.
 * Kendiliğinden hiçbir şey kurulmaz: kullanıcı "Güncelle" der, son onayı Android'in kendi ekranı ister.
 */
object Guncelleme {
    private const val KAYNAK = "https://api.github.com/repos/berkdemir18/BerkOS/releases/latest"
    private const val INDIRME = "https://github.com/berkdemir18/BerkOS/releases/download/"
    private const val GUN_MS = 24 * 60 * 60_000L
    /** İnternet yoktu ya da GitHub cevap vermedi: ertesi günü bekleme. */
    private const val HATA_MS = 60 * 60_000L
    private const val EN_BUYUK = 200_000_000L
    private const val DENEME = 3

    private class Parca(val ad: String, val paket: String, val dosya: String)

    // Radyo önce: BerkOS kendini güncellerken kapanır, sırada bekleyen iş kalmasın.
    private val PARCALAR = listOf(
        Parca("Radyo", RadyoKoprusu.PAKET, "BerkOS-Radyo.apk"),
        // Her çeşit yayında kendi paketini arar (Ek.YAYIN_DOSYASI); o yayında yoksa önerilmez.
        Parca("BerkOS", BuildConfig.APPLICATION_ID, Ek.YAYIN_DOSYASI),
    )

    class Yeni internal constructor(val surum: String, val notlar: String, internal val dosyalar: JSONArray, internal val eksik: List<String>) {
        /** "BerkOS 1.2", sadece radyo eskiyse "Radyo 1.2". */
        val ad get() = (if (BuildConfig.APPLICATION_ID in eksik) "BerkOS " else "Radyo ") + surum
    }

    /** İndirme ve kurulum sürerken ana ekrana yazılacaklar. */
    @Volatile var dinleyici: ((String) -> Unit)? = null
    @Volatile private var suruyor = false
    @Volatile private var bakiliyor = false
    /** Süren kurulumun numarası: temizlenen eski denemenin "iptal" haberi yenisine karışmasın. */
    @Volatile private var oturum = -1

    private fun soyle(yazi: String) = Ag.anada { dinleyici?.invoke(yazi) }

    /** Zamanı geldiyse GitHub'a sorar; hata sessiz geçilir. Bitince [cb]. */
    fun bak(ctx: Context, cb: () -> Unit) {
        if (bakiliyor) return
        val p = Salon.ayarlar(ctx)
        val gecen = System.currentTimeMillis() - p.getLong("guncelleme_bakildi", 0)
        if (gecen in 0 until GUN_MS) return
        bakiliyor = true
        Ag.arkada {
            val simdi = System.currentTimeMillis()
            try {
                val j = JSONObject(Ag.metin(KAYNAK))
                val dosyalar = JSONArray()
                j.getJSONArray("assets").let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let { d ->
                        dosyalar.put(JSONObject().put("ad", d.getString("name")).put("url", d.getString("browser_download_url"))
                            .put("boy", d.optLong("size")).put("ozet", d.yazi("digest")))
                    }
                }
                val kayit = JSONObject().put("surum", j.getString("tag_name").trim().removePrefix("v"))
                    .put("notlar", duzYazi(j.yazi("body"))).put("dosyalar", dosyalar)
                p.edit().putString("guncelleme", kayit.toString()).putLong("guncelleme_bakildi", simdi).apply()
            } catch (e: Exception) {
                Log.w("Salon", "sürüme bakılamadı", e)
                p.edit().putLong("guncelleme_bakildi", simdi - GUN_MS + HATA_MS).apply()
            } finally {
                bakiliyor = false
            }
            Ag.anada(cb)
        }
    }

    /** Son bakışta görülen, TV'dekinden yeni sürüm; yoksa null. */
    fun yeni(ctx: Context): Yeni? = runCatching {
        val j = JSONObject(Salon.ayarlar(ctx).getString("guncelleme", null) ?: return null)
        val surum = j.getString("surum")
        val dosyalar = j.getJSONArray("dosyalar")
        val gecilen = Salon.ayarlar(ctx).getStringSet("guncelleme_gecilen", emptySet())!!
        val eksik = PARCALAR.filter { x ->
            val kurulu = kurulu(ctx, x.paket)?.versionName
            kurulu != null && yeniMi(surum, kurulu) && dosya(dosyalar, x) != null && "${x.paket}@$surum" !in gecilen
        }.map { it.paket }
        if (eksik.isEmpty()) null else Yeni(surum, j.optString("notlar"), dosyalar, eksik)
    }.getOrNull()

    /** 1.10 > 1.9; sayı olmayan ek ("1.2-deneme") sayılmaz. */
    private fun yeniMi(a: String, b: String): Boolean {
        fun parca(s: String) = s.split('.').map { x -> x.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val x = parca(a); val y = parca(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val f = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (f != 0) return f > 0
        }
        return false
    }

    /** Yayın notundaki işaretleri (kalın, link, başlık) sil; TV'de birkaç satır yeter. */
    private fun duzYazi(s: String) = s.replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*`]{1,3}|^#+ *", RegexOption.MULTILINE), "")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }.map { if (it.startsWith("- ")) "•  " + it.drop(2) else it }
        .take(8).joinToString("\n") { if (it.length > 140) it.take(139).trimEnd() + "…" else it }

    private fun dosya(a: JSONArray, x: Parca): JSONObject? = (0 until a.length()).map { a.getJSONObject(it) }
        .firstOrNull { it.optString("ad") == x.dosya && it.optString("url").startsWith(INDIRME) }

    private fun kurulu(ctx: Context, paket: String): PackageInfo? =
        @Suppress("DEPRECATION") runCatching { ctx.packageManager.getPackageInfo(paket, PackageManager.GET_SIGNATURES) }.getOrNull()

    fun izinVar(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    /** Android'in "bu kaynağa izin ver" ekranı; TV doğrudan BerkOS'un anahtarını açamıyorsa listesi. */
    fun izinIste(ctx: Context) {
        val e = Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
        runCatching { ctx.startActivity(Intent(e, Uri.parse("package:${ctx.packageName}"))) }
            .recoverCatching { ctx.startActivity(Intent(e)) }
            .onFailure { soyle("TV ayarlarında \"Bilinmeyen uygulamalar\"dan BerkOS'a izin ver") }
    }

    /** Sıradaki eski uygulamayı indirir, doğrular ve Android'in kurulum onayını açar. */
    fun baslat(ctx0: Context) {
        val ctx = ctx0.applicationContext
        if (suruyor) return
        val y = yeni(ctx) ?: return
        val x = PARCALAR.first { it.paket == y.eksik.first() }
        val d = dosya(y.dosyalar, x) ?: return
        suruyor = true
        Ag.arkada {
            val klasor = File(ctx.cacheDir, "guncelleme").apply { deleteRecursively(); mkdirs() }
            val f = File(klasor, x.dosya)
            var siradaki = false
            try {
                soyle("${x.ad} ${y.surum} indiriliyor…")
                // Wi-Fi bir an kopunca bütün güncelleme yanmasın.
                for (deneme in 1..DENEME) {
                    try {
                        indir(d, f) { yuzde -> soyle("${x.ad} ${y.surum} indiriliyor… %$yuzde") }
                        break
                    } catch (e: IOException) {
                        if (e is Gecersiz || deneme == DENEME) throw e
                        Log.w("Salon", "indirme koptu, yeniden ($deneme)", e)
                        Thread.sleep(2_000)
                    }
                }
                if (x.paket == ctx.packageName) Ek.paketiAc(f)
                if (!dogrula(ctx, x, y.surum, f)) {
                    // O yayında bu uygulama değişmemiş: sıradakine geç.
                    suruyor = false
                    siradaki = true
                    return@arkada
                }
                kur(ctx, x, f)
                soyle("Çıkan soruda ${x.ad} için \"Güncelle\"yi seç")
            } catch (e: Exception) {
                Log.w("Salon", "güncellenemedi", e)
                suruyor = false
                soyle(if (e is Gecersiz) "İndirilen dosya doğrulanamadı, kurulmadı" else "Güncelleme indirilemedi, sonra yeniden dene")
            } finally {
                klasor.deleteRecursively()
                if (siradaki) { if (yeni(ctx) != null) baslat(ctx) else soyle("${x.ad} zaten güncel") }
            }
        }
    }

    private class Gecersiz(m: String) : IOException(m)

    private fun indir(d: JSONObject, hedef: File, ilerleme: (Int) -> Unit) {
        val boy = d.optLong("boy")
        if (boy !in 1..EN_BUYUK) throw Gecersiz("boy: $boy")
        val ozet = MessageDigest.getInstance("SHA-256")
        var inen = 0L
        var sonYuzde = 0
        Ag.akis(d.getString("url")) { girdi ->
            hedef.outputStream().use { cikti ->
                val b = ByteArray(64 * 1024)
                while (true) {
                    val n = girdi.read(b)
                    if (n < 0) break
                    inen += n
                    if (inen > boy) throw Gecersiz("beklenenden büyük")
                    ozet.update(b, 0, n)
                    cikti.write(b, 0, n)
                    val yuzde = (inen * 100 / boy).toInt()
                    if (yuzde >= sonYuzde + 5) { sonYuzde = yuzde; ilerleme(yuzde) }
                }
            }
        }
        if (inen != boy) throw IOException("yarım indi: $inen / $boy")
        val beklenen = d.optString("ozet")
        val cikan = "sha256:" + ozet.digest().joinToString("") { "%02x".format(it) }
        if (beklenen.startsWith("sha256:") && !beklenen.equals(cikan, true)) throw Gecersiz("özet tutmuyor")
    }

    /**
     * Paket adı ve imza TV'dekiyle aynı olmalı. Sürüm kodu daha yeni değilse (o yayında bu uygulama değişmemiş)
     * false: bir daha önerilmesin.
     */
    private fun dogrula(ctx: Context, x: Parca, surum: String, f: File): Boolean {
        @Suppress("DEPRECATION")
        val apk = ctx.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES) ?: throw Gecersiz("APK açılmadı")
        val eldeki = kurulu(ctx, x.paket) ?: throw Gecersiz("kurulu değil")
        @Suppress("DEPRECATION")
        fun imzalar(p: PackageInfo) = p.signatures?.toSet().orEmpty()
        if (apk.packageName != x.paket) throw Gecersiz("paket: ${apk.packageName}")
        if (imzalar(apk).isEmpty() || imzalar(apk) != imzalar(eldeki)) throw Gecersiz("imza farklı")
        if (kod(apk) > kod(eldeki)) return true
        val p = Salon.ayarlar(ctx)
        p.edit().putStringSet("guncelleme_gecilen", p.getStringSet("guncelleme_gecilen", emptySet())!! + "${x.paket}@$surum").apply()
        return false
    }

    private fun kod(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    private fun kur(ctx: Context, x: Parca, f: File) {
        val kurucu = ctx.packageManager.packageInstaller
        // Onaylanmadan kalan eski denemeler yer tutmasın.
        oturum = 0
        for (s in kurucu.mySessions) runCatching { kurucu.abandonSession(s.sessionId) }
        val no = kurucu.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(x.paket)
            setSize(f.length())
        })
        oturum = no
        // Kurulum bu süreci kapatır; yeni sürüm açılınca geri dönmesi gerektiğini buradan anlar.
        if (x.paket == ctx.packageName) Salon.ayarlar(ctx).edit().putLong("guncelleme_kuruluyor", System.currentTimeMillis()).commit()
        kurucu.openSession(no).use { s ->
            s.openWrite("apk", 0, f.length()).use { c -> f.inputStream().use { it.copyTo(c) }; s.fsync(c) }
            // Kurulum servisi sonucu bu niyetin içine yazıyor: değiştirilebilir olmalı (hedefi açıkça belli).
            val bayrak = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val niyet = Intent(ctx, GuncellemeAlici::class.java).putExtra("ad", x.ad)
            s.commit(PendingIntent.getBroadcast(ctx, no, niyet, bayrak).intentSender)
        }
    }

    /** Az önce kutudan güncellendiyse true: ekran BerkOS'a dönmeli. Bilgisayardan kurulumda izlenenin üstüne çıkılmaz. */
    fun yeniKuruldu(ctx: Context): Boolean =
        System.currentTimeMillis() - Salon.ayarlar(ctx).getLong("guncelleme_kuruluyor", 0) in 0 until 10 * 60_000L

    fun donuldu(ctx: Context) = Salon.ayarlar(ctx).edit().remove("guncelleme_kuruluyor").apply()

    internal fun sonuc(ctx: Context, i: Intent) {
        if (oturum >= 0 && i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != oturum) return
        val ad = i.getStringExtra("ad").orEmpty()
        when (val durum = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val onay = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                // Onay ekranı cevapsız kapanabiliyor; o zaman "Güncelle" yeniden denenebilsin.
                suruyor = false
                runCatching { ctx.startActivity(onay!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { soyle("Kurulum onayı açılamadı") }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                suruyor = false
                soyle("$ad güncellendi")
                baslat(ctx)
            }
            else -> {
                suruyor = false
                Log.w("Salon", "kurulum sonucu $durum: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                soyle(when (durum) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "Güncelleme iptal edildi"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "TV'de yer yok, $ad güncellenemedi"
                    else -> "$ad güncellenemedi"
                })
            }
        }
    }
}

/** Android'in kurulum servisi sonucu buraya bildirir. */
class GuncellemeAlici : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = Guncelleme.sonuc(ctx, i)
}
