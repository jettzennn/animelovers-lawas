package animelovers.rebornhd.data.repo.extract

/**
 * Extractor VidHide (morencius.com / vidhidevip.com) — riset R3-2 §2.2,
 * PRD REVISI 5 R3-2.
 *
 * Mekanisme (terbukti pada halaman asli morencius.com/embed/<id>,
 * 16.311 byte): halaman berisi Dean Edwards packer; setelah unpack,
 * JS berisi `var links={"hls4":...,"hls3":...,"hls2":...}` + setup
 * jwplayer `sources:[{file:links.hls4||links.hls3||links.hls2}]`.
 * Dipilih hls4 → hls3 → hls2 (urutan yang dipakai player).
 *
 * Pemetaan label (tier VidHide, hls4 terbaik — konsisten dengan
 * halaman asli yang hanya punya hls2+hls3 dan menyebut "480p"):
 * hls4 → "720p", hls3 → "480p", hls2 → "360p".
 *
 * Host CDN per video BERUBAH-UBAH (contoh teramati: *.acek-cdn.com,
 * *.radiantgroveproduction.cfd) — jadi host TIDAK di-allowlist;
 * yang divalidasi: https + bentuk path `/hls<2|3|4>/.../master.m3u8`
 * atau `master.txt`. URL ini berasal dari halaman VidHide yang
 * sudah divalidasi host-nya (morencius.com / vidhidevip.com) —
 * bukan dari string sembarang.
 */
object VidHideExtractor {

    data class VidHideHls(val url: String, val qualityLabel: String)

    /**
     * Dari HTML hasil unpack (atau HTML mentah — unpack dilakukan di
     * sini) → HLS terbaik. Null bila tidak ada `links` / tidak ada
     * varian yang valid. Halaman "File is no longer available..." →
     * null juga (video mati — lihat isDead).
     *
     * Urutan: hls4 (720p) → hls3 (480p) → hls2 (360p); tier yang
     * nilainya tidak valid dilewati.
     *
     * Parsing nilai "hlsN" dilakukan manual (indexOf + pindai
     * kutip), BUKAN regex: pola `"hls([234])"\s*:\s*"((?:\\.|[^"\\])*)"`
     * pada JS hasil unpack (belasan KB) membuat java.util.regex
     * rekursi per karakter sampai StackOverflowError (terbukti di
     * harness — pelajaran yang sama seperti PackerDecoder).
     */
    fun extractHls(html: String): VidHideHls? {
        if (isDead(html)) return null
        val unpacked = PackerDecoder.unpack(html) ?: return null
        for (tier in 4 downTo 2) {
            val raw = extractLinkValue(unpacked, "hls$tier") ?: continue
            val url = jsonUnescape(raw).trim()
            if (!isVidHideHlsUrl(url)) continue
            return VidHideHls(
                url = url,
                qualityLabel = when (tier) {
                    4 -> "720p"
                    3 -> "480p"
                    else -> "360p"
                }
            )
        }
        return null
    }

    /**
     * Nilai string untuk kunci "hlsN" dalam objek `links` hasil
     * unpack: cari `"hlsN"`, lalu `:` lalu string "..." (escape
     * `\"` / `\\` dihormati). Null bila kunci / nilai tak ditemukan.
     */
    private fun extractLinkValue(unpacked: String, key: String): String? {
        var idx = unpacked.indexOf("\"$key\"")
        if (idx < 0) return null
        idx = unpacked.indexOf(':', idx + key.length + 2)
        if (idx < 0) return null
        idx++
        while (idx < unpacked.length && unpacked[idx].isWhitespace()) idx++
        if (idx >= unpacked.length || unpacked[idx] != '"') return null
        idx++
        val sb = StringBuilder()
        while (idx < unpacked.length) {
            val c = unpacked[idx]
            if (c == '\\' && idx + 1 < unpacked.length) {
                sb.append(c)
                sb.append(unpacked[idx + 1])
                idx += 2
            } else if (c == '"') {
                return sb.toString()
            } else {
                sb.append(c)
                idx++
            }
        }
        return null
    }

    /**
     * Halaman VidHide untuk video yang sudah mati/dihapus:
     * "File is no longer available as it expired or has been deleted."
     * (teramati pada 2 embed morencius lain saat riset). Bukan salah
     * extractor — kandidat berikutnya yang dicoba.
     */
    fun isDead(html: String): Boolean =
        "File is no longer available" in html

    private fun isVidHideHlsUrl(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val rest = url.removePrefix("https://")
        val slash = rest.indexOf('/')
        if (slash < 0) return false
        val host = rest.substring(0, slash)
        if (host.isBlank() || '.' !in host) return false
        val path = rest.substring(slash)
        val pathNoQuery = path.substringBefore('?')
        if (!pathNoQuery.endsWith("master.m3u8") &&
            !pathNoQuery.endsWith("master.txt")
        ) return false
        return "/hls2/" in path || "/hls3/" in path || "/hls4/" in path
    }

    /** Unescape JSON dasar — pakai jsUnescape (menangani \/ \uXXXX \\ \" ... searah). */
    private fun jsonUnescape(raw: String): String =
        PackerDecoder.jsUnescape(raw)
}
