package animelovers.rebornhd.data.repo.extract

/**
 * Extractor mp4upload.com — riset R3-2 §2.4, PRD REVISI 5 R3-2.
 *
 * Mekanisme (terbukti pada halaman asli embed-<id>.html, 3.852 byte):
 * URL mp4 tertulis polos di HTML, tanpa obfuscation:
 *   player.src({
 *       type: "video/mp4",
 *       src: "https://<sub>.mp4upload.com:183/d/<token>/video.mp4"
 *   });
 * Host divalidasi: *.mp4upload.com (subdomain + port 183), https,
 * path berakhir .mp4.
 */
object Mp4UploadExtractor {

    private val PLAYER_SRC = Regex(
        """player\.src\(\{\s*type:\s*"video/mp4"\s*,\s*src:\s*"(https://[^"]+\.mp4)"""
    )

    /** Dari HTML embed → mp4 langsung. Null bila pola tidak ada / host tidak valid. */
    fun extractMp4(html: String): String? {
        val url = PLAYER_SRC.find(html)?.groupValues?.getOrNull(1) ?: return null
        return url.takeIf { isMp4UploadUrl(it) }
    }

    private fun isMp4UploadUrl(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val rest = url.removePrefix("https://")
        val slash = rest.indexOf('/')
        if (slash < 0) return false
        val hostPort = rest.substring(0, slash)
        val host = hostPort.substringBefore(':').lowercase()
        if (host != "mp4upload.com" && !host.endsWith(".mp4upload.com")) return false
        val pathNoQuery = rest.substring(slash).substringBefore('?')
        return pathNoQuery.endsWith(".mp4")
    }
}
