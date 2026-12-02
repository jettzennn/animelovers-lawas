package animelovers.rebornhd.data.repo.extract

/**
 * Extractor gdriveplayer.to — riset R3-2 §2.1, PRD REVISI 5 R3-2.
 *
 * Mekanisme (terbukti ujung-ke-ujung pada halaman asli Kimi no Na wa,
 * 30.834 byte): script inline berisi `var k="<kunci>",b=atob("<blob>")`;
 * tiap byte blob di-XOR dengan kunci berulang → string JS berisi setup
 * JWPlayer, antara lain:
 *   HLS="hlsplaylist.php?s=<base64>&idhls=<base64>.m3u8" (relatif)
 *   DLURL="/download.php?hash=<...>" (endpoint unduhan)
 * Playlist HLS terverifikasi live (200, 386.397 byte, 1.621 segmen).
 *
 * Catatan blob: string blob di HTML mengandung escape JS (`\`) —
 * sebelum decode base64, karakter di luar alfabet base64 dibuang
 * (atob JS mengabaikannya juga). Decoder base64 ditulis sendiri
 * (murni Kotlin) — java.util.Base64 butuh API 26 (minSdk 21) dan
 * android.util.Base64 tidak jalan di JVM harness.
 *
 * DLURL: di-parse (terbukti ada) TAPI TIDAK dipakai untuk opsi
 * Download — diverifikasi 2026-12-02: GET ke download.php (polos,
 * +cookie halaman embed, +Referer halaman embed) selalu menjawab
 * 400 "bad id" (6 byte). Memakainya berarti mengunduh file "bad id"
 * palsu — dilarang PRD. Download film tetap Pixeldrain-only sampai
 * alur unduh gdriveplayer terverifikasi terpisah.
 */
object GdrivePlayerExtractor {

    data class GdrivePlayerResult(
        /** URL playlist HLS ABSOLUT (https://gdriveplayer.to/hlsplaylist.php?...). */
        val hlsUrl: String,
        /** DLURL absolut bila ada — HANYA data, jangan dipakai unduh (lihat atas). */
        val downloadUrl: String?
    )

    private val KEY_BLOB = Regex(
        """var k="([^"]+)",b=atob\("([^"]+)"\)"""
    )
    private val HLS_VALUE = Regex("""HLS\s*[=:]\s*"([^"]+)""")
    private val DLURL_VALUE = Regex("""DLURL\s*[=:]\s*"([^"]+)""")

    /** Dari HTML embed → HLS + DLURL. Null bila pola kunci/blob/HLS tidak ada. */
    fun extract(html: String): GdrivePlayerResult? {
        val m = KEY_BLOB.find(html) ?: return null
        val key = m.groupValues[1].encodeToByteArray()
        if (key.isEmpty()) return null
        val blobText = m.groupValues[2]
            .filter { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=" }
        val blob = base64Decode(blobText) ?: return null
        val plain = ByteArray(blob.size) { i ->
            (blob[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        val js = plain.toString(Charsets.UTF_8)
        val hls = HLS_VALUE.find(js)?.groupValues?.getOrNull(1) ?: return null
        if (!hls.startsWith("hlsplaylist.php?")) return null
        val dl = DLURL_VALUE.find(js)?.groupValues?.getOrNull(1)
        val downloadUrl = dl
            ?.takeIf { it.startsWith("/download.php?hash=") }
            ?.let { "https://gdriveplayer.to$it" }
        return GdrivePlayerResult(
            hlsUrl = "https://gdriveplayer.to/$hls",
            downloadUrl = downloadUrl
        )
    }

    /**
     * Decode base64 standar (murni Kotlin — tanpa java.util.Base64 /
     * android.util.Base64). Karakter padding '=' di akhir; input yang
     * mengandung karakter di luar alfabet HARUS sudah dibersihkan
     * pemanggil (lihat extract). Null bila panjang tidak valid.
     */
    fun base64Decode(text: String): ByteArray? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val clean = text.trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length % 4 == 1) return null
        val out = ByteArray(clean.length * 3 / 4 + 3)
        var outLen = 0
        var i = 0
        while (i < clean.length) {
            var n = 0
            var bits = 0
            var j = 0
            while (j < 4 && i + j < clean.length) {
                val v = alphabet.indexOf(clean[i + j])
                if (v < 0) return null
                n = (n shl 6) or v
                bits += 6
                j++
            }
            // Grup terakhir bisa kurang dari 4 karakter (padding '='
            // sudah dibuang): geser akumulator supaya byte lengkap
            // berada di ujung atas sebelum dikeluarkan.
            val byteCount = bits / 8
            val aligned = n shr (bits - byteCount * 8)
            for (k in 0 until byteCount) {
                out[outLen++] =
                    ((aligned shr ((byteCount - 1 - k) * 8)) and 0xFF).toByte()
            }
            i += 4
        }
        return out.copyOf(outLen)
    }
}
