package animelovers.rebornhd.data.model

import com.google.gson.annotations.SerializedName

/**
 * Model jadwal tayang API Animekompi v11 (v2.0.15 — sumber data kini
 * API Animekompi v11, bukan Sanka).
 *
 * Bentuk live (GET api/schedule, terverifikasi 2026-12-02):
 * {"days":[{"day":"Senin","items":[
 *    {"animeSlug":"...","title":"...","cover":"/api/img/covers/...jpg",
 *     "episode":8,"time":"2026-11-25T05:04:35.000Z"}]}]}
 *
 * - `days` = 7 hari (Senin 10, Selasa 8, Rabu 8, Kamis 8, Jumat 12,
 *   Sabtu 11, Minggu 20 — total 77 pada data 02 Des).
 * - `episode` ANGKA (bukan string) — dibaca lewat Gson ke String
 *   (lenient: JsonReader.nextString menerima token angka) lalu
 *   ke Int lewat toIntOrNull di logika slot mingguan.
 * - `time` STRING ISO-8601 UTC apa adanya (jangan di-parse di model) —
 *   itu jam tayang TERAKHIR; slot mingguan dihitung dari hari + jam WIB
 *   item itu (lihat ScheduleCountdown.nextSlotMs).
 * - `cover` PATH RELATIF — ditempel base URL lewat posterUrl.
 * - Tidak ada field genre/status di payload ini — badge status kartu
 *   preview diisi dari data home bila slug cocok (lihat SankaRepository),
 *   penyaringan Ecchi/donghua lewat pencocokan slug juga.
 * - Label `day` server = hari tayang (Senin..Minggu).
 */

/** Satu hari dalam respons {days: [...]}. */
data class SankaScheduleResponse(
    @SerializedName("days") val days: List<SankaScheduleDay>? = null
)

data class SankaScheduleDay(
    @SerializedName("day") val day: String? = null,
    @SerializedName(value = "items", alternate = ["list"]) val list: List<SankaScheduleItem>? = null
)

data class SankaScheduleItem(
    @SerializedName("title") val title: String? = null,
    @SerializedName(value = "slug", alternate = ["animeSlug"]) val slug: String? = null,
    @SerializedName(value = "poster", alternate = ["cover"]) val poster: String? = null,
    @SerializedName("episode") val episode: String? = null,
    @SerializedName("time") val time: String? = null
) {
    /** Poster: path relatif v11 ditempel base URL (lihat resolvePosterUrl). */
    val posterUrl: String get() = resolvePosterUrl(poster ?: "")

    val displayTitle: String get() = title ?: ""
}
