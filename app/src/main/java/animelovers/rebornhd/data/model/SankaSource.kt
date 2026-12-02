package animelovers.rebornhd.data.model

/**
 * Sumber putar yang sudah di-resolve PlayerRepository — SATU episode bisa
 * punya beberapa kandidat, diurutkan sesuai prioritas rantai fallback
 * (v2.0.7 item 14–16 — revisi atas T1b):
 *  (1) Pixeldrain direct 720p (sources[], kind "direct")
 *  (2) Stream token Animekompi 720p (mirrors[], type "mp4" — 206 terbukti)
 *  (3) Blogger hasil ekstrak itag 22 (720p) → 18 (360p)
 *  (4) ok.ru hasil ekstrak tier hd (720p) → sd (480p) — lapis 2
 *  (5) Samehadaku Blogger hasil ekstrak itag 22 (720p) → 18 (360p) — lapis 3
 *  (6) Film (R3-2, v2.0.15 Revisi 3): extractor per host — gdriveplayer
 *      HLS → VidHide HLS → vip69 mp4 → mp4upload mp4 → filedon HLS →
 *      ok.ru manifest (lapis ok.ru) → shortener (redirect → host tujuan).
 *      Hanya bila lapis 1–5 kosong (film tanpa Pixeldrain/token/Blogger/
 *      ok.ru/Samehadaku).
 *  Bila semua lapis gagal → gagal jujur (toast + keluar, seperti asli).
 *  v2.0.8 item 5 (D-web): kandidat embed DIHAPUS — tidak ada
 *  lagi jalur "Putar lewat website".
 *
 * URL hasil ekstrak/token diambil SEGAR tiap putar — tidak pernah disimpan
 * di DB/riwayat (kedaluwarsa: expire + sig + terikat IP).
 */
enum class PlayableKind {
    DIRECT_720,
    TOKEN_720,
    BLOGGER_720,
    BLOGGER_360,
    OKRU_720,
    OKRU_360,
    SAMEHADAKU_720,
    SAMEHADAKU_360,
    /** HLS gdriveplayer.to (R3-2) — playlist hlsplaylist.php (Kimi 480p). */
    GDRIVEPLAYER_HLS,
    /** HLS VidHide morencius.com / vidhidevip.com (R3-2) — master hls2/3/4. */
    VIDHIDE_HLS,
    /** mp4 langsung vip69.mecdn.website / Rumble CDN (R3-2) — BTTH 720p. */
    VIP69_720,
    /** mp4 langsung mp4upload.com (R3-2). */
    MP4UPLOAD_MP4,
    /** HLS filedon.co (R3-2) — media.hls_url. */
    FILEDON_HLS
}

data class PlayableSource(
    val url: String,
    val kind: PlayableKind,
    /**
     * Label JUJUR yang tampil di pemain.
     * "720p" = file 720p (Pixeldrain/token/Blogger itag 22/ok.ru tier hd/
     *   Samehadaku itag 22).
     * "360p" = Blogger itag 18 (Animekompi maupun Samehadaku) — DITAMPILKAN
     *   APA ADANYA (bukan "480p"): desain §14.2 hanya mengenal 720p/480p
     *   karena saat ditulis hanya ada dua sumber itu; mengklaim 480p
     *   untuk stream 360p adalah membesarkan kualitas. Bila Desainer
     *   memutuskan lain, ubah di sini.
     * "480p" = ok.ru tier sd (tangga kualitas ok.ru: mobile/lowest/low/
     *   sd/hd/full = 144/240/360/480/720/1080p; label dikoreksi ke tinggi
     *   AKTUAL saat frame pertama lewat onVideoSizeChanged).
     * "1080p" DILARANG di mana pun — tidak ada sumber 1080p yang bisa
     *   di-streaming (hanya label di shortlink unduhan).
     */
    val qualityLabel: String
) {
    /** Tier HD (720p) — target tombol `resolution` saat ini di SD. */
    val isHd: Boolean get() = qualityLabel == "720p"
}
