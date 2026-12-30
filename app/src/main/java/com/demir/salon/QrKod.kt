package com.demir.salon

import android.graphics.Bitmap

/**
 * Küçük QR üretici: tek boy (sürüm 4, 33x33, L düzeyi), 78 bayta kadar metin. Kısa bir ağ adresi için yeter,
 * dışarıdan kütüphane gerekmez.
 */
object QrKod {
    private const val N = 33
    private const val VERI = 80
    private const val DUZELTME = 20

    /** Açık zeminde koyu kareler; kenarda okuyucuların istediği 4 karelik boşluk. */
    fun resim(metin: String, kare: Int, koyu: Int, acik: Int): Bitmap {
        val m = uret(metin)
        val n = N + 8
        val p = IntArray(n * n) { acik }
        for (y in 0 until N) for (x in 0 until N) if (m[y][x]) p[(y + 4) * n + x + 4] = koyu
        val kucuk = Bitmap.createBitmap(p, n, n, Bitmap.Config.ARGB_8888)
        return Bitmap.createScaledBitmap(kucuk, n * kare, n * kare, false)
    }

    fun uret(metin: String): Array<BooleanArray> {
        val dizi = kodSozcukleri(metin.toByteArray())
        return (0..7).map { ciz(dizi, it) }.minBy { ceza(it) }
    }

    private fun kodSozcukleri(b: ByteArray): IntArray {
        require(b.size <= VERI - 2) { "QR için uzun: ${b.size}" }
        val bit = ArrayList<Int>()
        fun yaz(d: Int, n: Int) { for (i in n - 1 downTo 0) bit += (d shr i) and 1 }
        yaz(4, 4)
        yaz(b.size, 8)
        for (x in b) yaz(x.toInt() and 255, 8)
        yaz(0, minOf(4, VERI * 8 - bit.size))
        while (bit.size % 8 != 0) bit += 0
        val veri = bit.chunked(8).map { it.fold(0) { t, x -> t * 2 + x } }.toMutableList()
        var dolgu = 0xEC
        while (veri.size < VERI) { veri += dolgu; dolgu = dolgu xor 0xEC xor 0x11 }
        return (veri + duzeltme(veri)).toIntArray()
    }

    /** GF(256) çarpımı (0x11D). */
    private fun carp(a: Int, b: Int): Int {
        var s = 0
        for (i in 7 downTo 0) {
            s = (s shl 1) xor ((s ushr 7) * 0x11D)
            s = s xor (((b ushr i) and 1) * a)
        }
        return s
    }

    /** Reed-Solomon düzeltme baytları. */
    private fun duzeltme(veri: List<Int>): List<Int> {
        val bolen = IntArray(DUZELTME).also { it[DUZELTME - 1] = 1 }
        var kok = 1
        repeat(DUZELTME) {
            for (j in 0 until DUZELTME) {
                bolen[j] = carp(bolen[j], kok)
                if (j + 1 < DUZELTME) bolen[j] = bolen[j] xor bolen[j + 1]
            }
            kok = carp(kok, 2)
        }
        val kalan = IntArray(DUZELTME)
        for (d in veri) {
            val f = d xor kalan[0]
            for (i in 0 until DUZELTME - 1) kalan[i] = kalan[i + 1]
            kalan[DUZELTME - 1] = 0
            for (i in 0 until DUZELTME) kalan[i] = kalan[i] xor carp(bolen[i], f)
        }
        return kalan.toList()
    }

    private fun ciz(dizi: IntArray, maske: Int): Array<BooleanArray> {
        val m = Array(N) { BooleanArray(N) }
        val sabit = Array(N) { BooleanArray(N) }
        fun koy(x: Int, y: Int, k: Boolean) {
            if (x in 0 until N && y in 0 until N) { m[y][x] = k; sabit[y][x] = true }
        }
        for (i in 0 until N) { koy(6, i, i % 2 == 0); koy(i, 6, i % 2 == 0) }
        for ((ox, oy) in listOf(3 to 3, N - 4 to 3, 3 to N - 4)) for (dy in -4..4) for (dx in -4..4) {
            val u = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
            koy(ox + dx, oy + dy, u != 2 && u != 4)
        }
        for (dy in -2..2) for (dx in -2..2) koy(26 + dx, 26 + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)

        // Biçim bilgisi: L düzeyi (01) + maske, BCH ile.
        val d = (1 shl 3) or maske
        var r = d
        repeat(10) { r = (r shl 1) xor ((r ushr 9) * 0x537) }
        val bic = ((d shl 10) or r) xor 0x5412
        fun b(i: Int) = (bic ushr i) and 1 != 0
        for (i in 0..5) koy(8, i, b(i))
        koy(8, 7, b(6)); koy(8, 8, b(7)); koy(7, 8, b(8))
        for (i in 9..14) koy(14 - i, 8, b(i))
        for (i in 0..7) koy(N - 1 - i, 8, b(i))
        for (i in 8..14) koy(8, N - 15 + i, b(i))
        koy(8, N - 8, true)

        var i = 0
        var sag = N - 1
        while (sag >= 1) {
            if (sag == 6) sag = 5
            for (dikey in 0 until N) for (j in 0..1) {
                val x = sag - j
                val y = if ((sag + 1) and 2 == 0) N - 1 - dikey else dikey
                if (sabit[y][x]) continue
                val k = i < dizi.size * 8 && (dizi[i ushr 3] ushr (7 - (i and 7))) and 1 != 0
                i++
                m[y][x] = k xor when (maske) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
            }
            sag -= 2
        }
        return m
    }

    /** Maske seçimi: uzun tek renk şeritler ve 2x2 bloklar okumayı zorlaştırır. */
    private fun ceza(m: Array<BooleanArray>): Int {
        var c = 0
        for (a in 0 until N) for (yatay in listOf(true, false)) {
            var boy = 0
            var son = false
            for (b in 0 until N) {
                val k = if (yatay) m[a][b] else m[b][a]
                if (b > 0 && k == son) boy++ else { if (boy >= 5) c += boy - 2; boy = 1; son = k }
            }
            if (boy >= 5) c += boy - 2
        }
        for (y in 0 until N - 1) for (x in 0 until N - 1)
            if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) c += 3
        return c
    }
}
