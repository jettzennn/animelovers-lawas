package animelovers.rebornhd.data.model

import animelovers.rebornhd.util.Constants
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

/**
 * Model respons API Animekompi v11 langsung (v2.0.15 — sumber data kini
 * API Animekompi v11, bukan Sanka). Nama class/model DIPERTAHANKAN
 * sebagai label internal (lihat PRD v2.0.15 §B1) — yang berubah adalah
 * ISI + SUMBER DATA-nya. Semua field angka/string yang rawan dibaca
 * sebagai JsonElement (lihat LenientJson).
 *
 * Bentuk v11 (terverifikasi live 2026-12-02):
 * - home: TANPA amplop — field langsung di top-level.
 * - search/genre/terbaru: amplop {data[], page, totalPages, total}.
 * - detail: {anime, genres, episodes[], batchDownloads}.
 * - episode: {episode, anime, genres, sources, downloads, prev, next,
 *   episodeList}; mirror di endpoint terpisah .../mirrors.
 * - Kunci di home datang DOBEL (camelCase + snake_case) — Gson `alternate`
 *   membaca keduanya; field v11 yang bernama lain dipetakan lewat
 *   `alternate` juga (mis. episodeNumber, animeTitle, trailerUrl).
 * - Cover berupa PATH RELATIF ("/api/img/...") — ditempel base URL
 *   lewat resolvePosterUrl (lihat di bawah).
 */

// ---- Poster (v2.0.15 — aturan baru v11) ----
//
// Cover v11 berupa PATH RELATIF ("/api/img/...") — ditempel
// ANIMEKOMPI_BASE_URL di posterUrl; URL absolut (http/https) dipakai
// apa adanya. TIDAK ADA lagi host v10 di payload v11, dan TIDAK ADA
// proxy gambar apa pun. Semua pemuatan poster mengalir lewat posterUrl
// (adapter, Detail, player, riwayat).
//
// rewritePosterHost di bawah ini DIPERTAHANKAN (bukan untuk data v11):
// pemanggil BEKU loadPoster (AnimeAdapters) + header player
// (VideoPlayActivity) masih memakainya untuk baris DB lama yang
// posternya masih URL absolut host lama — server lama masih me-redirect
// 301 ke v11 (terverifikasi live 2026-12-02), jadi baris lama tetap
// tampil. JANGAN hapus fungsi ini selama pemanggil beku itu ada.
fun resolvePosterUrl(raw: String?): String {
    val url = raw?.trim().orEmpty()
    if (url.isEmpty()) return ""
    if (url.startsWith("http://") || url.startsWith("https://")) return url
    if (url.startsWith("/")) return Constants.ANIMEKOMPI_BASE_URL + url.drop(1)
    return url
}

// ---- Tulis ulang host poster lama (legacy — lihat catatan di atas) ----
//
// Hanya host persis "v10.animekompi.sbs" yang ditulis ulang; URL lain
// (token stream, s4.anilist.co, dsb.) TIDAK PERNAH disentuh.
fun rewritePosterHost(url: String): String {
    if (!url.contains("v10.animekompi.sbs")) return url
    return try {
        val uri = java.net.URI(url)
        if (uri.host?.lowercase() == "v10.animekompi.sbs") {
            java.net.URI(
                uri.scheme, uri.userInfo, "v11.animekompi.sbs",
                uri.port, uri.path, uri.query, uri.fragment
            ).toString()
        } else url
    } catch (e: Exception) {
        url
    }
}

// ---- Amplop + paginasi ----

data class SankaEnvelope<T>(
    @SerializedName("status") val status: String? = null,
    @SerializedName("data") val data: T? = null,
    @SerializedName("message") val message: String? = null,
    @SerializedName("pagination") val pagination: SankaPagination? = null
)

data class SankaPagination(
    @SerializedName("current_page") val currentPage: Int = 1,
    @SerializedName("max_page") val maxPage: Int = 1,
    @SerializedName("has_next") val hasNext: Boolean = false,
    @SerializedName("has_prev") val hasPrev: Boolean = false,
    @SerializedName("next_page") val nextPage: JsonElement? = null,
    @SerializedName("total") val total: JsonElement? = null
) {
    val totalInt: Int get() = total.asLenientInt(0)
}

// ---- Amplop daftar v11 (search/genre/terbaru) ----
//
// {data: [...], page, totalPages, total} — dipakai SankaRepository
// untuk endpoint daftar v11 (dibangun lewat TypeToken.getParameterized,
// BUKAN subclass TypeToken anonim — aturan R8 v2.0.4).
data class SankaPage<T>(
    @SerializedName("data") val data: List<T>? = null,
    @SerializedName("page") val page: Int? = null,
    @SerializedName("totalPages") val totalPages: Int? = null,
    @SerializedName("total") val total: Int? = null
)

// ---- Genre ----

data class SankaGenre(
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("name") val name: String? = null
)

// ---- Anime (ringkasan: home, search, genre, popular, ongoing, ...) ----
//
// Bentuk live v11 (home featured / search / genre — sama persis):
// {id: 4424, title, slug, cover: "/api/img/covers/<slug>.jpg" (PATH
//  RELATIF — ditempel base URL lewat posterUrl), banner: null,
//  rating: 8.19 (number) atau "8.19" (string, di detail) atau null,
//  views: 1321 (0 = tidak ada data), type: "TV", status: "ongoing",
//  year: 2026, studio, synopsis, genres: [{slug, name}]}
// Field lama Sanka (poster/image/url/episode) tidak dikirim v11 —
// tetap dideklarasikan (null) supaya konstruksi manual + data lama
// tidak pecah; posterUrl memakai yang tersedia (poster/image/cover).
data class SankaAnime(
    @SerializedName("id") val idRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("poster") val poster: String? = null,
    @SerializedName("image") val image: String? = null,
    @SerializedName("cover") val cover: String? = null,
    @SerializedName("rating") val ratingRaw: JsonElement? = null,
    @SerializedName("views") val viewsRaw: JsonElement? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("status") val status: String? = null,
    @SerializedName("year") val yearRaw: JsonElement? = null,
    @SerializedName("studio") val studio: String? = null,
    @SerializedName("synopsis") val synopsis: String? = null,
    @SerializedName("genres") val genres: List<SankaGenre>? = null,
    @SerializedName("episode") val episodeText: String? = null,
    @SerializedName("url") val url: String? = null
) {
    val id: Int get() = idRaw.asLenientInt(0)

    /** Poster: ketiga kunci berisi URL yang sama — pakai yang tersedia. */
    val posterUrl: String get() = resolvePosterUrl(poster ?: image ?: cover ?: "")

    val ratingText: String get() = ratingRaw.asLenientRatingText()
    val ratingValue: Double? get() = ratingRaw.asLenientDouble()

    /** 0 = Animekompi tidak memberi jumlah tonton untuk item ini. */
    val views: Int get() = viewsRaw.asLenientInt(0)

    val year: Int get() = yearRaw.asLenientInt(0)
    val genreSlugs: List<String> get() = genres.orEmpty().mapNotNull { it.slug }
    val genreNames: String get() = genres.orEmpty().mapNotNull { it.name }.joinToString(", ")
    val displayTitle: String get() = title ?: ""
}

// ---- Beranda ----
//
// data: {featured, latestEpisodes (+ latest_episodes),
//        popularWeekly (+ popular_weekly), popularMonthly (+ popular_monthly),
//        popularAllTime (+ popular_all_time), ongoing, completed, movies,
//        trendingToday (+ trending_today)}
// featured/popular/ongoing/completed/movies/trending = SankaAnime.
// latestEpisodes = SankaEpisodeItem.
data class SankaHome(
    @SerializedName("featured")
    val featured: List<SankaAnime>? = null,
    @SerializedName(value = "latestEpisodes", alternate = ["latest_episodes"])
    val latestEpisodes: List<SankaEpisodeItem>? = null,
    @SerializedName(value = "popularWeekly", alternate = ["popular_weekly"])
    val popularWeekly: List<SankaAnime>? = null,
    @SerializedName(value = "popularMonthly", alternate = ["popular_monthly"])
    val popularMonthly: List<SankaAnime>? = null,
    @SerializedName(value = "popularAllTime", alternate = ["popular_all_time"])
    val popularAllTime: List<SankaAnime>? = null,
    @SerializedName(value = "ongoing") val ongoing: List<SankaAnime>? = null,
    @SerializedName(value = "completed") val completed: List<SankaAnime>? = null,
    @SerializedName(value = "movies") val movies: List<SankaAnime>? = null,
    @SerializedName(value = "trendingToday", alternate = ["trending_today"])
    val trendingToday: List<SankaAnime>? = null,
    @SerializedName("latestTotalPages") val latestTotalPages: Int? = null
) {
    /** Terlaris: mingguan dulu (paling segar), lalu sepanjang masa. */
    val popular: List<SankaAnime>
        get() = popularWeekly?.takeIf { it.isNotEmpty() }
            ?: popularAllTime?.takeIf { it.isNotEmpty() }
            ?: popularMonthly.orEmpty()

    /**
     * SEMUA daftar home digabung — kolam pencocokan slug untuk
     * penyaring donghua/Ecchi (R3-4a). JANGAN pakai `popular` sebagai
     * kolam: ia hanya satu dari tiga daftar popular (mingguan ATAU
     * sepanjang masa ATAU bulanan) — begitu `popularWeekly` terisi,
     * `popularMonthly`/`popularAllTime` tidak pernah masuk kolam, dan
     * judul donghua yang hanya ada di sana (kasus live 02 Des:
     * lingwu-continent di popularMonthly) lolos penyaring. `popular`
     * tetap dipakai untuk TAMPILAN Terlaris — yang dilarang hanya
     * memakainya sebagai SATU-SATUNYA kolam penyaring.
     */
    val allAnime: List<SankaAnime>
        get() = featured.orEmpty() + ongoing.orEmpty() +
            completed.orEmpty() + movies.orEmpty() +
            popularWeekly.orEmpty() + popularMonthly.orEmpty() +
            popularAllTime.orEmpty() + trendingToday.orEmpty()

    /** Isi default Jelajahi (genre "Semua", tanpa query): dari home, tanpa
     *  request tambahan. /list (4815 judul, 6,3 MB) sengaja TIDAK dipakai —
     *  terlalu berat untuk koneksi seluler lambat. */
    val browseDefault: List<SankaAnime>
        get() = ongoing.orEmpty() + completed.orEmpty() + movies.orEmpty()
}

// ---- Item episode terbaru (home.latestEpisodes + /terbaru) ----
//
// Bentuk live v11:
// {slug (SLUG EPISODE), episodeNumber: "21" (STRING), animeTitle,
//  animeSlug, animeType, animeStatus, animeUncensored, cover (PATH
//  RELATIF), createdAt} — title TIDAK ADA (judul tampil = animeTitle).
// Field lama Sanka (title/episode/anime_title/...) dipetakan lewat
// `alternate` supaya payload lama + konstruksi manual tetap jalan.
data class SankaEpisodeItem(
    @SerializedName("title") val title: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName(value = "episode", alternate = ["episodeNumber"]) val episodeRaw: JsonElement? = null,
    @SerializedName(value = "anime_title", alternate = ["animeTitle"]) val animeTitle: String? = null,
    @SerializedName(value = "anime_slug", alternate = ["animeSlug"]) val animeSlug: String? = null,
    @SerializedName(value = "anime_type", alternate = ["animeType"]) val animeType: String? = null,
    @SerializedName(value = "anime_status", alternate = ["animeStatus"]) val animeStatus: String? = null,
    @SerializedName("poster") val poster: String? = null,
    @SerializedName("image") val image: String? = null,
    @SerializedName("cover") val cover: String? = null,
    @SerializedName(value = "released_at", alternate = ["releasedAt"]) val releasedAt: String? = null
) {
    val episodeNumber: Int get() = episodeRaw.asLenientInt(0)
    val posterUrl: String get() = resolvePosterUrl(poster ?: image ?: cover ?: "")
}

// ---- Detail anime ----
//
// Bentuk live v11: {anime: {...}, genres: [...], episodes: [...],
// batchDownloads: [...]} — repository menggabungkan `anime` +
// `genres` + `episodes` tingkat atas ke dalam kelas ini.
// anime: {id, title, slug, cover (RELATIF), banner, rating: 8 (number)
//  atau "8.19" (string), views, type, status, year, studio,
//  duration: "23 min. per ep.", season, trailerUrl (id YouTube),
//  uncensored, genres: [{name, slug}], synopsis}
// episodes: [{number (ANGKA), title, releasedAt, slug}] — dipetakan
//  di SankaDetailEpisode (num ← number, date ← releasedAt).
data class SankaDetail(
    @SerializedName("id") val idRaw: JsonElement? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("slug") val slug: String? = null,
    @SerializedName("poster") val poster: String? = null,
    @SerializedName("image") val image: String? = null,
    @SerializedName("cover") val cover: String? = null,
    @SerializedName("rating") val ratingRaw: JsonElement? = null,
    @SerializedName("views") val viewsRaw: JsonElement? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("status") val status: String? = null,
    @SerializedName("year") val yearRaw: JsonElement? = null,
    @SerializedName("studio") val studio: String? = null,
    @SerializedName("duration") val duration: String? = null,
    @SerializedName("season") val season: String? = null,
    @SerializedName("synopsis") val synopsis: String? = null,
    @SerializedName("genres") val genres: List<SankaGenre>? = null,
    @SerializedName("episodes") val episodes: List<SankaDetailEpisode>? = null,
    @SerializedName(value = "trailer", alternate = ["trailerUrl"]) val trailer: String? = null,
    @SerializedName("uncensored") val uncensored: Boolean = false
) {
    val posterUrl: String get() = resolvePosterUrl(poster ?: image ?: cover ?: "")
    val ratingText: String get() = ratingRaw.asLenientRatingText()
    val views: Int get() = viewsRaw.asLenientInt(0)
    val year: Int get() = yearRaw.asLenientInt(0)
    val genreSlugs: List<String> get() = genres.orEmpty().mapNotNull { it.slug }
    val genreNames: String get() = genres.orEmpty().mapNotNull { it.name }.joinToString(", ")
    val displayTitle: String get() = title ?: ""

    fun toAnime(): SankaAnime = SankaAnime(
        idRaw = idRaw,
        title = title,
        slug = slug,
        poster = posterUrl,
        ratingRaw = ratingRaw,
        viewsRaw = viewsRaw,
        type = type,
        status = status,
        yearRaw = yearRaw,
        studio = studio,
        synopsis = synopsis,
        genres = genres
    )
}
