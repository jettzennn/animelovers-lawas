package animelovers.rebornhd.data.model

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

/**
 * Model respons episode API Animekompi v11 (v2.0.15 — sumber data kini
 * API Animekompi v11, bukan Sanka).
 *
 * GET /api/episodes/:slug (JAMAK — tunggal 404):
 * {episode: {id, slug, number (ANGKA), numberLabel, title (null),
 *  cover, views, createdAt, releasedAt}, anime: {...}, genres: [...],
 *  sources: [...], downloads: [...], prev: {...}|null, next: {...}|null,
 *  episodeList: [...]}
 * Mirror di endpoint terpisah GET /api/episodes/:slug/mirrors:
 * {mirrors: [{serverName, embedUrl, embedType, quality}]}.
 *
 * PERINGATAN SLUG: slug episode WAJIB diambil dari respons detail
 * (episodes[].slug) atau episode_list — JANGAN dirangkai sendiri.
 * Buktinya: ep 1–3, 5, 6 Ao no Hako berakhiran "-subtitle-indonesia",
 * tapi ep 4 slug-nya "ao-no-hako-season-2-episode-4" (tanpa akhiran).
 * Slug yang ditebak (termasuk dari judul) bisa 404 "Episode not found".
 */

// ---- Sumber video (sources[]) ----
//
// Bentuk live v11: {id, label: "Pixel HD" | "Server GDrive" |
//  "HD Pahe" | "Server VidHide" | "Server Mp4upload",
//  url, kind: "embed" (kebanyakan) atau "direct" (Pixel HD kadang
//  /api/file/ langsung), quality: null (SELALU null — baca label)}
// Pixel HD v11 dua bentuk: /api/file/<id> langsung, ATAU halaman
// pixeldrain.com/u/<id> — yang halaman ditulis ulang ke /api/file/<id>
// oleh PlayerRepository.
data class SankaSourceItem(
    @SerializedName("id") val idRaw: JsonElement? = null,
    @SerializedName("label") val label: String? = null,
    @SerializedName("url") val url: String? = null,
    @SerializedName("kind") val kind: String? = null,
    @SerializedName("quality") val quality: String? = null
)

// ---- Mirror (mirrors[]) ----
//
// Bentuk live v11 (endpoint /mirrors terpisah):
// {serverName, embedUrl, embedType: "embed", quality: ""} —
// kebanyakan embed. Pixel HD kadang bertipe "mp4" dengan embedUrl
// RELATIF "/api/episodes/stream/<token>" (fixture v11 2026-12-02) —
// itu stream token Animekompi; pemain TIDAK memakai URL relatif
// (validasi L1 menuntut https absolut), jadi lapis token tetap
// dormant — file 720p yang sama dicapai lewat Pixeldrain
// (sources Pixel HD: /api/file/ langsung atau /u/ yang ditulis ulang).
data class SankaMirror(
    @SerializedName(value = "name", alternate = ["serverName"]) val name: String? = null,
    @SerializedName("server") val server: String? = null,
    @SerializedName(value = "url", alternate = ["embedUrl"]) val url: String? = null,
    @SerializedName(value = "type", alternate = ["embedType"]) val type: String? = null,
    @SerializedName("quality") val quality: String? = null
)

// ---- Episode sebelum/berikutnya (prev/next) ----
//
// {id, slug, number, numberLabel: null, title} atau null.
data class SankaPrevNext(
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("number") val numberRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null
) {
    val number: Int get() = numberRaw.asLenientInt(0)
}

// ---- Item daftar episode (episode_list[]) ----
//
// {id, title, slug, number} — number di sini NUMBER (311), tapi di
// tempat lain bisa string: tetap lewat asLenientInt.
data class SankaEpisodeListItem(
    @SerializedName("id") val idRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("number") val numberRaw: JsonElement? = null
) {
    val number: Int get() = numberRaw.asLenientInt(0)
}

// ---- Item episode di respons detail (detail.episodes[]) ----
//
// Bentuk live v11: {number (ANGKA — "1" juga muncul di judul),
//  title, releasedAt, slug, cover, views} — `num`/`date` lama
// dipetakan lewat `alternate`.
data class SankaDetailEpisode(
    @SerializedName(value = "num", alternate = ["number"]) val numRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName(value = "date", alternate = ["releasedAt"]) val date: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("url") val url: String? = null
) {
    val number: Int get() = numRaw.asLenientInt(0)
}

// ---- Respons episode lengkap ----
//
// DIRAKIT repository dari respons v11 /api/episodes/{slug} (bukan
// di-parse langsung — bentuk v11 bersarang: {episode, anime, genres,
// sources, downloads, prev, next, episodeList} + mirrors dari endpoint
// terpisah). `title` = judul episode (bisa null di v11 — diambil dari
// episodeList bila ada, lalu "Anime Episode N"); `episode` = nomor
// (ANGKA v11); `mirrors` diisi PlayerRepository dari episodeMirrors();
// `downloads[]` (bila ada, isinya HALAMAN unduhan (acefile/gofile/
// pixeldrain /u/), BUKAN URL file langsung — jangan dipakai untuk
// unduh; unduhan hanya lewat Pixeldrain dari sources/mirrors).

// Model Samehadaku ada di SamehadakuModels.kt (bukan di sini —
// deklarasi ganda di dua file membuat Gradle gagal kompilasi, C-1).
data class SankaEpisodeData(
    @SerializedName("id") val idRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("episode") val episodeRaw: JsonElement? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("detail_slug") val detailSlug: String? = null,
    @SerializedName("anime_slug") val animeSlug: String? = null,
    @SerializedName("anime_title") val animeTitle: String? = null,
    @SerializedName("prev_episode") val prevEpisode: String? = null,
    @SerializedName("next_episode") val nextEpisode: String? = null,
    @SerializedName("prev") val prev: SankaPrevNext? = null,
    @SerializedName("next") val next: SankaPrevNext? = null,
    @SerializedName("default_iframe") val defaultIframe: String? = null,
    @SerializedName("mirrors") val mirrors: List<SankaMirror>? = null,
    @SerializedName("sources") val sources: List<SankaSourceItem>? = null,
    @SerializedName("anime") val anime: SankaAnime? = null,
    @SerializedName("episode_list") val episodeList: List<SankaEpisodeListItem>? = null
) {
    val episodeNumber: Int get() = episodeRaw.asLenientInt(0)
    val prevSlug: String? get() = prevEpisode?.takeIf { it.isNotBlank() } ?: prev?.slug
    val nextSlug: String? get() = nextEpisode?.takeIf { it.isNotBlank() } ?: next?.slug
}
