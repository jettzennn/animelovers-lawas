package animelovers.rebornhd.data.repo.extract

import java.net.URI

/**
 * Pemetaan host extractor film (R3-2) — fungsi MURNI supaya harness
 * bisa mengujinya tanpa jaringan.
 *
 * Aturan allowlist (L1): hanya host di bawah ini yang boleh di-fetch
 * sebagai halaman embed. Host lain yang muncul di sources[]/mirrors[]
 * (helvid.net, vectorx.top, player.abyssplayer.com, gdplayer.to,
 * novaplayer.top, berkasdrive, dll.) → UNKNOWN: TIDAK di-fetch,
 * TIDAK jadi kandidat (0 — dilaporkan jujur, bukan dipaksakan).
 * Shortener (short.ink / short.icu) bukan host video: fetch-nya
 * mengikuti redirect HTTP sampai URL akhir, lalu dispatch ulang ke
 * host tujuan (bila tujuannya host yang dikenal; bila tujuannya
 * helvid/vectorx sendiri → tetap 0 kandidat).
 */
enum class FilmHost {
    GDRIVEPLAYER,
    VIDHIDE,
    VIP69,
    MP4UPLOAD,
    FILEDON,
    OKRU,
    SHORTENER,
    UNKNOWN
}

object FilmExtractors {

    /** Host extractor untuk satu URL embed (null/blank/bukan https → UNKNOWN). */
    fun hostOf(url: String?): FilmHost {
        val uri = try {
            URI((url ?: "").trim())
        } catch (e: Exception) {
            return FilmHost.UNKNOWN
        }
        if (uri.scheme?.lowercase() != "https") return FilmHost.UNKNOWN
        val host = uri.host?.lowercase() ?: return FilmHost.UNKNOWN
        return when {
            host == "gdriveplayer.to" -> FilmHost.GDRIVEPLAYER
            host == "morencius.com" || host == "vidhidevip.com" ||
                host.endsWith(".morencius.com") || host.endsWith(".vidhidevip.com") ->
                FilmHost.VIDHIDE
            host == "vip69.mecdn.website" -> FilmHost.VIP69
            host == "mp4upload.com" || host.endsWith(".mp4upload.com") ||
                host == "www.mp4upload.com" -> FilmHost.MP4UPLOAD
            host == "filedon.co" -> FilmHost.FILEDON
            host == "ok.ru" -> FilmHost.OKRU
            host == "short.ink" || host == "short.icu" -> FilmHost.SHORTENER
            else -> FilmHost.UNKNOWN
        }
    }

    fun isShortener(url: String?): Boolean = hostOf(url) == FilmHost.SHORTENER

    /**
     * Normalisasi URL embed dari API: `//host/...` (protocol-relative,
     * bentuk live gdriveplayer di v11) → `https://host/...`; https
     * dipakai apa adanya. Null bila kosong / bukan http(s).
     */
    fun normalizeEmbedUrl(url: String?): String? {
        val trimmed = (url ?: "").trim()
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        return try {
            val uri = URI(withScheme)
            if (uri.scheme?.lowercase() != "https") return null
            if (uri.host.isNullOrBlank()) return null
            withScheme
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Label kualitas jujur dari label sumber v11 ("720p [1]", "480p [1]",
     * "Pixel HD", ...). Angka 360/480/720 dipakai apa adanya; "1080p"
     * (atau lebih) DITOLAK — tidak pernah ditampilkan; tanpa angka →
     * default host. "480p" = default konservatif (kualitas file tidak
     * dinyatakan di halaman host); "720p" = default bila setup host
     * menyatakannya (vip69).
     */
    fun qualityLabel(sourceLabel: String?, default: String): String {
        val n = Regex("""(\d+)\s*p""").find(sourceLabel ?: "")
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (n == 360 || n == 480 || n == 720) "${n}p" else default
    }
}
