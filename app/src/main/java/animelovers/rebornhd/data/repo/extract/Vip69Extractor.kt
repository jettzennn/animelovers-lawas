package animelovers.rebornhd.data.repo.extract

/**
 * Extractor vip69.mecdn.website ("Premium", player Anichin) —
 * riset R3-2 §2.3, PRD REVISI 5 R3-2.
 *
 * Mekanisme (terbukti pada halaman asli k.php?id=<id>, 4.466 byte):
 * setup JWPlayer di-packing (Dean Edwards packer, decoder yang sama
 * dengan VidHide); setelah unpack, setup berisi:
 *   jwplayer(...).setup({playlist:[{sources:[{file:"https://<sub>.cdn.rumble.cloud/video/.../<id>.mp4", type:"mp4", label:"720p"}]}]})
 * File mp4 langsung di Rumble CDN — diputar Media3 sebagai mp4.
 *
 * Host divalidasi: *.cdn.rumble.cloud (subdomain per video), https,
 * path berakhir .mp4. Label diambil dari setup bila ada dan waras
 * (360/480/720p — "1080p" DITOLAK); bila tidak ada → "720p"
 * (satu-satunya setup yang teramati berlabel 720p).
 */
object Vip69Extractor {

    data class Vip69Mp4(val url: String, val qualityLabel: String)

    private val MP4_FILE = Regex(
        """file\s*:\s*"(https://[^"]+\.mp4[^"]*)"""
    )
    private val SETUP_LABEL = Regex(
        """label\s*:\s*"(\d+)\s*p"""
    )

    /** Dari HTML embed → mp4 + label. Null bila tidak ada file mp4. */
    fun extractMp4(html: String): Vip69Mp4? {
        val unpacked = PackerDecoder.unpack(html) ?: return null
        val m = MP4_FILE.find(unpacked) ?: return null
        val url = PackerDecoder.jsUnescape(m.groupValues[1])
        if (!isRumbleMp4Url(url)) return null
        val labelNum = SETUP_LABEL.find(unpacked)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        val qualityLabel = if (labelNum == 360 || labelNum == 480 || labelNum == 720) {
            "${labelNum}p"
        } else {
            "720p"
        }
        return Vip69Mp4(url = url, qualityLabel = qualityLabel)
    }

    private fun isRumbleMp4Url(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val rest = url.removePrefix("https://")
        val slash = rest.indexOf('/')
        if (slash < 0) return false
        val host = rest.substring(0, slash).lowercase()
        if (host != "cdn.rumble.cloud" && !host.endsWith(".cdn.rumble.cloud")) return false
        val pathNoQuery = rest.substring(slash).substringBefore('?')
        return pathNoQuery.endsWith(".mp4")
    }
}
