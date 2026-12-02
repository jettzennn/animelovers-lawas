package animelovers.rebornhd.data.repo.extract

/**
 * Extractor filedon.co — riset R3-2 §2.5, PRD REVISI 5 R3-2.
 *
 * Mekanisme (terbukti pada halaman asli /view/<id>, ±124 KB — SPA Vue
 * + metadata file tertanam sebagai JSON ter-escape HTML di halaman):
 *   "media":{"preview_url":null,"hls_url":"https://filedon.co/media/<id>/hls.m3u8",...}
 * URL playlist HLS terverifikasi live (200, application/vnd.apple.mpegurl,
 * 72.487 byte, #EXTM3U VOD).
 *
 * Bila `"hls_url":null` (transcode_status "pending" — teramati pada
 * video Conan 29; URL hasil rakitan `.../hls.m3u8` menjawab 404) →
 * null (bukan kandidat, bukan error). Rute member
 * `member/files/.../hls.m3u8` butuh login (302) — JANGAN PERNAH
 * dipakai. Kredensial S3 milik filedon yang ikut tertanam di HTML
 * publiknya BUKAN milik kita — tidak dipakai, tidak ditulis.
 *
 * Host divalidasi: filedon.co persis, path `/media/<slug>/hls.m3u8`.
 */
object FiledonExtractor {

    private val HLS_URL = Regex(
        """"hls_url"\s*:\s*"(https://[^"]+)"""
    )

    /** Dari HTML embed/view → URL playlist HLS. Null bila tidak ada / masih null. */
    fun extractHls(html: String): String? {
        val normalized = html
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&#x22;", "\"")
            .replace("&amp;", "&")
        val url = HLS_URL.find(normalized)?.groupValues?.getOrNull(1) ?: return null
        return url.takeIf { isFiledonHlsUrl(it) }
    }

    private fun isFiledonHlsUrl(url: String): Boolean {
        if (!url.startsWith("https://filedon.co/media/")) return false
        val pathNoQuery = url.removePrefix("https://filedon.co").substringBefore('?')
        if (!pathNoQuery.endsWith("/hls.m3u8")) return false
        val slug = pathNoQuery.removePrefix("/media/").removeSuffix("/hls.m3u8")
        return slug.isNotBlank() && !slug.contains("/")
    }
}
