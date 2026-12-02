package animelovers.rebornhd.data.repo

import android.util.Log
import animelovers.rebornhd.data.api.RateLimitException
import animelovers.rebornhd.data.api.SankaApiErrorException
import animelovers.rebornhd.data.api.SankaEmptyResponseException
import animelovers.rebornhd.data.api.SankaHttpException
import animelovers.rebornhd.data.api.SankaTransport
import animelovers.rebornhd.data.local.FavoriteDao
import animelovers.rebornhd.data.local.VideoDao
import animelovers.rebornhd.data.local.entity.FavoriteEntity
import animelovers.rebornhd.data.local.entity.VideoEntity
import animelovers.rebornhd.data.model.SankaAnime
import animelovers.rebornhd.data.model.SankaDetail
import animelovers.rebornhd.data.model.SankaEpisodeData
import animelovers.rebornhd.data.model.SankaEpisodeItem
import animelovers.rebornhd.data.model.SankaEpisodeListItem
import animelovers.rebornhd.data.model.SankaGenre
import animelovers.rebornhd.data.model.SankaHome
import animelovers.rebornhd.data.model.SankaPage
import animelovers.rebornhd.data.model.SankaScheduleDay
import animelovers.rebornhd.data.model.SankaScheduleResponse
import animelovers.rebornhd.data.model.SankaDetailEpisode
import animelovers.rebornhd.data.model.SankaMirror
import animelovers.rebornhd.data.model.SankaPrevNext
import animelovers.rebornhd.data.model.SankaSourceItem
import animelovers.rebornhd.util.Constants
import animelovers.rebornhd.util.DiagError
import animelovers.rebornhd.util.DiagLog
import animelovers.rebornhd.util.DiagLogger
import animelovers.rebornhd.util.WeeklySlot
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSyntaxException
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.lang.reflect.Type
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SankaRepository"

/**
 * Encode satu segmen path / nilai query (persen-encode UTF-8).
 *
 * Meniru perilaku Retrofit lama yang digantikan transport WebView:
 * huruf/angka ASCII + `-._~` dibiarkan, sisanya jadi %XX (spasi → %20,
 * `%` → %25 — double-encoding slug percent-encoded DITOLERANSI Sanka,
 * dibuktikan Cari Bug v2.0.1: detail double-encoded → 200). Murni
 * (bisa diuji tanpa Android — android.net.Uri melempar Stub di JVM).
 */
internal fun encodeSegment(value: String): String {
    val hex = "0123456789ABCDEF"
    val sb = StringBuilder()
    for (octet in value.toByteArray(Charsets.UTF_8)) {
        val c = octet.toInt() and 0xFF
        if ((c in 0x30..0x39) || (c in 0x41..0x5A) || (c in 0x61..0x7A) ||
            c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
        ) {
            sb.append(c.toChar())
        } else {
            sb.append('%')
            sb.append(hex[c shr 4])
            sb.append(hex[c and 0x0F])
        }
    }
    return sb.toString()
}

/**
 * Repository Animekompi v11 — sumber data kini API Animekompi v11
 * langsung (v2.0.15), bukan Sanka. Nama class DIPERTAHANKAN sebagai
 * label internal (lihat PRD v2.0.15 §B1).
 *
 * v2.0.2: transport diganti OkHttp → WebView tersembunyi (transport
 * WebView lama) — sidik TLS OkHttp diblokir Cloudflare dari IP HP Faygo, WebView adalah
 * Chrome asli yang terbukti lolos. API PUBLIK repository TIDAK berubah
 * (home/terbaru/search/genre/detail/episode + riwayat/favorit + gerbang
 * Ecchi) — UI + PlayerRepository tidak disentuh.
 *
 * v2.0.15: transport kembali OkHttp polos (AnimekompiTransport) — v11
 * tidak punya pendeteksi bot seperti Plana di Sanka. Endpoint + cara
 * baca amplop diganti (lihat tabel PRD §B1): home TANPA amplop;
 * search/genre/terbaru beramplop {data, page, totalPages, total};
 * detail {anime, genres, episodes[]}; episode {episode, anime, ...}
 * + mirrors terpisah; schedule {days: [{day, items: [...]}]}.
 * Cache + TTL + retry + throttle TIDAK BERUBAH SAMA SEKALI.
 *
 * v2.0.3: WebView DITEMPEL ke decor view MainActivity (1×1 px, tak
 * terlihat) + UA tanpa "Version/4.0" — v2.0.2 yang tak tertempel tidak
 * memicu onPageFinished di Vivo Faygo. Alasan gagal kini terlihat
 * (exception transport berjenis + Log.e + toast beralasan).
 *
 * v2.0.4 — DIAGNOSTIK: data-null amplop (home/detail/episode) kini
 * SankaApiErrorException — status + message Sanka ikut dibawa ke toast,
 * dan 300 karakter pertama raw response di-Log.e. Dulu IOException
 * polos ("...kosong") yang tak terpetakan → toast generik buta di HP
 * (v2.0.3). Terbaru/search/genre TETAP `data ?: emptyList()` (daftar
 * kosong = layar kosong tanpa toast — perilaku lama, sengaja).
 *
 * DISIPLIN RATE LIMIT (PRD v2 §4.3 — 3 pelanggaran = BAN PERMANEN):
 *  1. Throttle ≥1,4 detik antar request (di transport, bukan lagi
 *     interceptor OkHttp).
 *  2. Cache agresif di memori (home/detail 10 menit, search/genre 5 menit).
 *  3. Dedup: fetch dengan kunci yang SAMA lewat SATU Mutex per kunci —
 *     request kedua menunggu yang pertama lalu mendapat hasil cache.
 *     Kunci BERBEDA tidak saling menahan (dulu satu Mutex global —
 *     retry/backoff satu layar menahan semua layar lain).
 *  4. Satu layar = satu request berjalan — tanpa fan-out paralel,
 *     tanpa prefetch rakus. Pembatalan (layar ditinggalkan) membatalkan
 *     coroutine pemanggil; request yang sedang jalan di jaringan tidak
 *     diulang untuk layar yang sama.
 *  5. 429 → RateLimitException, TIDAK PERNAH di-retry. Pesan jujur ke user.
 *  6. 500 (scraper Animekompi timeout — teramati live 2026-11-17, detail
 *     sempat 500 dua kali lalu 200) + gagal jaringan → retry maks 3×
 *     dengan backoff 2 dtk / 4 dtk.
 *  7. Episode TIDAK PERNAH di-cache: URL sumber kedaluwarsa (expire + sig
 *     + terikat IP) — diambil segar tiap putar.
 *
 * Riwayat & favorit: kunci idtitle kini SLUG Sanka (D4 — riwayat/favorit
 * v1 dihapus bersih oleh migrasi destruktif; skema tabel tidak berubah).
 * Method DAO sudah suspend (Room menjalankannya di luar Main) — repository
 * memanggilnya langsung tanpa withContext tambahan.
 */
class SankaRepository(
    private val transport: SankaTransport,
    private val videoDao: VideoDao,
    private val favoriteDao: FavoriteDao,
    /**
     * File cache disk Beranda (v2.0.7 #3) — null = tanpa disk (dipakai
     * suite uji). Di aplikasi diisi AnimeloversApp dengan
     * File(filesDir, "home_cache.json"). Isi: JSON mentah /home.
     * TTL = TTL_HOME_MS (10 menit), diukur dari lastModified file.
     */
    private val homeDiskFile: File? = null,
    /**
     * Logger diagnostik (v2.0.9 item 4) — null = tanpa log (dipakai suite
     * uji). Di aplikasi diisi AnimeloversApp. HANYA mencatat — tidak
     * menambah request, tidak mengubah retry/throttle, tidak menelan
     * CancellationException.
     */
    private val diagLogger: DiagLogger? = null
) {

    private val gson = Gson()

    /**
     * Transport yang sama untuk adapter Samehadaku (v2.0.7 item 16) —
     * throttle 1.400 ms + Mutex + timeout 30 dtk berlaku untuk semua
     * sumber; Samehadaku TIDAK membawa client sendiri.
     */
    fun samehadakuTransport(): SankaTransport = transport

    // ---- Cache + dedup ----

    private data class CacheEntry(val atMs: Long, val value: Any)

    // ConcurrentHashMap: kunci berbeda boleh dibaca/ditulis bersamaan
    // (masing-masing dijaga Mutex per kuncinya sendiri).
    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /**
     * Mutex PER KUNCI cache — fetch `search:naruto` tidak menahan
     * `detail:x` (satu Mutex global dulu menahan semua fetch selama I/O
     * + backoff retry). Throttle 1,4 detik TETAP berlaku — itu di
     * transport WebView, bukan di sini — jadi perbaikan ini tidak
     * membuka celah rate limit.
     */
    private val keyMutexes = mutableMapOf<String, Mutex>()

    private fun mutexFor(key: String): Mutex = synchronized(keyMutexes) {
        keyMutexes.getOrPut(key) { Mutex() }
    }

    companion object {
        const val TTL_HOME_MS = 10 * 60 * 1000L
        const val TTL_SEARCH_MS = 5 * 60 * 1000L
        const val TTL_DETAIL_MS = 10 * 60 * 1000L

        /**
         * TTL cache disk indeks donghua (R3-4b): 7 hari — daftar genre
         * berubah pelan (judul baru sesekali), jadi seminggu sekali
         * cukup; sinkron hanya 12 request berurutan per minggu.
         */
        const val TTL_DONGHUA_INDEX_MS = 7 * 24 * 60 * 60 * 1000L
        const val DONGHUA_INDEX_FILE_NAME = "donghua_index.json"
        const val DONGHUA_GENRE_SLUG = "donghua"
        /** Pengaman sinkron: jangan pernah fetch lebih dari ini. */
        const val DONGHUA_INDEX_MAX_PAGES = 50

        /**
         * Sortir hasil pencarian client-side (v2.0.6 #3, diperkuat v2.0.7
         * #13, v2.0.10 #5) — urutan server BUKAN relevansi (live "one
         * piece": judul utama "One Piece" (TV) ada di posisi 19 dari 24,
         * di atasnya 16 Movie + 5 Special; live "nanatsu no taizai":
         * Season 2 SEBELUM Season 1, Movie di atas — urutan server acak).
         * Aturan STABIL (urutan relatif di dalam tiap kelompok
         * dipertahankan — sortedWith Kotlin stabil):
         *  1. judul persis sama dengan query (case-insensitive, trim) —
         *     sufiks "[...]" di akhir judul DIABAIKAN (v2.0.10 #5:
         *     "Tonari no Totoro [My Neighbor Totoro]" adalah judul persis
         *     untuk query "tonari no totoro");
         *  2. entri awal seri (tanpa nomor musim) dulu, lalu Season 1, 2,
         *     3, 4… — lewat [seasonRankFor];
         *  3. type: TV dulu, lalu Special, ONA/OVA, Movie terakhir;
         *  4. seri TV lanjutan/spinoff lain (judul tidak diawali query,
         *     atau berawalan ":" — subjudul seri lain) setelahnya,
         *     urutan server dipertahankan.
         * Fungsi MURNI (bisa diuji unit tanpa Android/jaringan).
         */
        fun sortSearchResults(query: String, list: List<SankaAnime>): List<SankaAnime> {
            val q = query.trim()
            return list.sortedWith(
                compareBy<SankaAnime>(
                    { if (stripBracketSuffix(it.displayTitle).equals(q, ignoreCase = true)) 0 else 1 },
                    {
                        when (it.type?.trim()?.lowercase()) {
                            "movie" -> 4
                            "special" -> 2
                            "ona", "ova" -> 3
                            else -> 1 // "TV" + type kosong/tak dikenal
                        }
                    },
                    { seasonRankFor(q, it.displayTitle) }
                )
            )
        }

        /**
         * Buang sufiks "[...]" di akhir judul (v2.0.10 #5) — Sanka
         * menambahkan nama Inggris dalam kurung siku ke banyak judul
         * ("Tonari no Totoro [My Neighbor Totoro]") sehingga uji
         * kesamaan persis selalu gagal. Hanya sufiks di AKHIR yang
         * dibuang; "[...]" di tengah judul dibiarkan.
         */
        fun stripBracketSuffix(title: String): String =
            title.trim().replace(Regex("""\s*\[[^\]]*\]\s*$"""), "").trim()

        /**
         * Peringkat musim dari judul (v2.0.10 #5 — menggantikan
         * seasonNumberFor yang terlalu ketat):
         * - Judul TIDAK diawali query → MAX (bukan seri ini — paling akhir).
         * - Sisa judul diawali ":" / " - " (subjudul seri lain — mis.
         *   "Nanatsu no Taizai: Mokushiroku no Yonkishi Season 2") →
         *   MAX juga: musim itu milik seri ber-subjudul, bukan musim
         *   seri utama — ia tetap diurutkan SETELAH Season 1–4 seri
         *   utama (regresi v2.0.7 dipertahankan).
         * - Selain itu, cari pola "Season N" / "Nth Season" DI MANA PUN
         *   di sisa judul → nomor musim itu. Contoh: "Tantei wa Mou,
         *   Shindeiru. Season 2" untuk query "tantei wa mou" → 2 (dulu
         *   null karena ada ", Shindeiru." di tengah — S2 jadi terurut
         *   di atas S1).
         * - Diawali query + TANPA pola musim → 0 (judul dasar / awal
         *   seri — di atas Season 2, 3, …). Contoh: "Tantei wa Mou,
         *   Shindeiru." untuk query "tantei wa mou" → 0.
         */
        fun seasonRankFor(query: String, title: String): Int {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return Int.MAX_VALUE
            val t = title.trim()
            if (!t.lowercase().startsWith(q)) return Int.MAX_VALUE
            val rest = t.substring(q.length).trim()
            // Subjudul seri lain (":" / " - ") — musim di dalamnya bukan
            // musim seri utama (mis. "…: Mokushiroku no Yonkishi Season 2").
            // F-5: `rest` sudah di-trim, jadi pola " - " (dengan spasi
            // depan) TIDAK PERNAH cocok — uji "-" tanpa spasi depan.
            if (rest.startsWith(":") || rest.startsWith("-")) return Int.MAX_VALUE
            Regex("""Season\s+(\d+)""", RegexOption.IGNORE_CASE).find(rest)?.let {
                return it.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
            }
            Regex("""(\d+)(st|nd|rd|th)\s+Season""", RegexOption.IGNORE_CASE)
                .find(rest)?.let {
                    return it.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
                }
            return 0
        }

        /**
         * Pilih slug episode bernomor [episode] dari daftar (nomor, slug)
         * (v2.0.10 #1 — bug "Episode 1" One Piece memutar Episode
         * Spesial/Wano).
         *
         * Akar: daftar episode Sanka bisa berisi DUA entri bernomor sama —
         * entri "Episode Spesial"/batch diletakkan PALING DEPAN (paling
         * baru) sementara episode asli ada di belakangnya. Grid hanya
         * menampilkan nomor sekali (distinct), tapi lookup lama memakai
         * `firstOrNull { it.number == episode }` di daftar MENTAH → kena
         * yang spesial.
         *
         * Aturan pilih (berlaku umum):
         *  1. slug berpola episode asli (`episode-<n>-` / `episode-<n>`
         *     di akhir slug) — mis. "…episode-1-sub-indo";
         *  2. bila tidak ada, entri pertama yang BUKAN spesial/batch;
         *  3. bila semuanya spesial/batch, entri pertama (jangan gagal
         *     total — lebih baik memutar sesuatu daripada toast).
         * Pola dijangkar tanda "-" / akhir slug supaya nomor 1 tidak
         * salah cocok dengan "episode-11"/"episode-12". Fungsi MURNI.
         */
        fun pickEpisodeSlug(numberedSlugs: List<Pair<Int, String?>>, episode: Int): String? {
            // F-2 Cari Bug v2.0.10: entri blank/null dilewati SEBELUM
            // memilih — dulu entri blank pertama "menang" aturan 2/3 lalu
            // `.takeIf { isNotBlank() }` → null, dan slug valid di
            // belakangnya tidak pernah tercapai.
            val matches = numberedSlugs.filter { it.first == episode }
                .mapNotNull { (_, slug) -> slug?.takeIf { it.isNotBlank() } }
            if (matches.isEmpty()) return null
            matches.firstOrNull { slug -> isRealEpisodeSlug(slug, episode) }
                ?.let { return it }
            matches.firstOrNull { slug -> !isSpecialOrBatchSlug(slug) }
                ?.let { return it }
            return matches.firstOrNull()
        }

        private fun isRealEpisodeSlug(slug: String?, episode: Int): Boolean {
            if (slug.isNullOrBlank()) return false
            // Slug spesial/batch BUKAN episode asli — walau mengandung
            // pola "episode-<n>-" (mis. "…episode-1-batch-sub-indo").
            if (isSpecialOrBatchSlug(slug)) return false
            val s = slug.lowercase()
            return s.contains("episode-$episode-") || s.endsWith("episode-$episode")
        }

        private fun isSpecialOrBatchSlug(slug: String?): Boolean {
            val s = (slug ?: "").lowercase()
            return "spesial" in s || "special" in s || "batch" in s
        }

        /**
         * Label endpoint search untuk baris log (v2.0.10 #6) — query
         * dipangkas ke 40 karakter (batas PRD v2.0.9) supaya query yang
         * gagal tercatat TANPA menulis query utuh bila panjang.
         */
        fun searchEndpointLabel(query: String): String =
            "search:${query.trim().take(40)}"

        /**
         * Kunci cache untuk LOG (L-4 Pentest v2.0.9) — query pencarian
         * dipangkas ke 40 karakter di baris log. Kunci cache ASLI (penuh)
         * tetap dipakai untuk identitas cache; yang dipangkas hanya
         * tampilannya di log (bentuk kunci: "search:<query>:<page>" —
         * query bisa mengandung ':', jadi page diambil dari belakang).
         */
        fun logKeyForCache(key: String): String {
            if (!key.startsWith("search:")) return key
            val page = key.substringAfterLast(':')
            val query = key.removePrefix("search:").substringBeforeLast(':')
            return "search:${query.take(40)}:$page"
        }
    }

    /**
     * Status + message dari body JSON v11 (bila ada, dan berupa string) —
     * dipakai untuk SankaApiErrorException. Bukan JsonObject utuh:
     * hanya dua string ini yang dibaca; body yang bukan objek JSON
     * (mis. HTML error) → (null, null), tanpa lempar.
     */
    private fun bodyStatusMessage(raw: String): Pair<String?, String?> {
        val obj = try {
            gson.fromJson(raw, JsonObject::class.java)
        } catch (e: Exception) {
            null
        } ?: return null to null
        fun str(key: String): String? {
            val el = obj.get(key) ?: return null
            return if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString else null
        }
        return str("status") to str("message")
    }

    /**
     * Body {"status":"error","message":"..."} (HTTP 200) = API menjawab
     * TAPI tanpa data — lempar SankaApiErrorException (status + message
     * asli ikut dibawa supaya toast bisa menulis penyebabnya).
     *
     * Dilempar DI LUAR callWithRetry (seperti requireData dulu) — error
     * API yang deterministik TIDAK di-retry 3×; satu request, langsung
     * toast. Body tanpa "status" (semua respons v11 normal) → diam.
     */
    private fun throwIfApiError(raw: String, label: String) {
        val (status, message) = bodyStatusMessage(raw)
        if (status != "error") return
        Log.e(TAG, "$label: status error (message=$message); raw=${raw.take(300)}")
        // v2.0.9 item 4: error API ikut ke Konsol — TANPA raw (raw hanya
        // boleh ke logcat, tidak pernah ke log diagnostik).
        diagLogger?.warn(DiagLog.TAG_REPO, "$label: status error (message=$message)")
        throw SankaApiErrorException(status, message)
    }

    /**
     * Home v11 wajib membawa SEDIKITNYA satu daftar (featured /
     * latestEpisodes / popular / ongoing / completed / movies /
     * trendingToday) — daftar boleh KOSONG (itu data valid), tapi bila
     * SEMUANYA null, bodi itu bukan home v11 (mis. "{}" atau cache disk
     * format lama Sanka yang hanya punya status/data). Dipakai home()
     * (lempar) + homeDiskCached() (anggap rusak).
     */
    private fun hasHomeSections(home: SankaHome): Boolean =
        home.featured != null || home.latestEpisodes != null ||
            home.popularWeekly != null || home.popularMonthly != null ||
            home.popularAllTime != null || home.ongoing != null ||
            home.completed != null || home.movies != null ||
            home.trendingToday != null

    // Tipe Gson untuk amplop daftar v11 — DIBANGUN DENGAN
    // TypeToken.getParameterized, BUKAN subclass TypeToken anonim
    // (v2.0.4, perbaikan R8): R8 Full Mode di build Release
    // menggabungkan subclass TypeToken anonim + menghapus generic
    // Signature, sehingga constructor TypeToken melempar
    // IllegalStateException di APK Release (bug v2.0.0–v2.0.3 —
    // Beranda + Jelajahi "Gagal memuat" padahal server sehat).
    // getParameterized membangun tipe dari Class biasa — tidak ada
    // subclass anonim yang bisa digabung/dihapus R8. Aturan keep Gson
    // di proguard-rules.pro adalah lapis kedua untuk model + anotasi
    // SerializedName.
    //
    // PERHATIAN: SankaPage<T> sudah membawa `data: List<T>` — tipenya
    // SankaPage<X> LANGSUNG (bukan SankaPage<List<X>> seperti amplop
    // Sanka dulu yang `data: T`).
    private fun <T> pageListType(itemClass: Class<T>): Type =
        TypeToken.getParameterized(SankaPage::class.java, itemClass).type

    // Gson mengembalikan null (bukan throw) untuk body kosong / literal
    // `null` — samakan dengan converter Retrofit lama: itu IOException,
    // bukan NPE yang bocor ke UI. Jenisnya SankaEmptyResponseException
    // (v2.0.3) supaya toast bisa menulis alasannya ("respons kosong").
    private fun <T> parseJson(raw: String, dataClass: Class<T>): T =
        gson.fromJson(raw, dataClass)
            ?: throw SankaEmptyResponseException()

    private fun <T> parsePageList(raw: String, itemClass: Class<T>): SankaPage<T> =
        gson.fromJson(raw, pageListType(itemClass))
            ?: throw SankaEmptyResponseException()

    private suspend fun <T : Any> cached(key: String, ttlMs: Long, block: suspend () -> T): T {
        val mutex = mutexFor(key)
        mutex.withLock {
            val entry = cache[key]
            if (entry != null && System.currentTimeMillis() - entry.atMs < ttlMs) {
                // v2.0.9 item 4: hit cache memori — tanpa jaringan, tanpa ms.
                // L-4 Pentest v2.0.9: kunci yang ditulis ke log dipangkas
                // (query search maks 40 karakter) — kunci cache ASLI tetap
                // penuh (identitas cache tidak berubah).
                diagLogger?.info(DiagLog.TAG_REPO, "${logKeyForCache(key)}: cache memori")
                @Suppress("UNCHECKED_CAST")
                return entry.value as T
            }
            val t0 = System.currentTimeMillis()
            val result = block()
            val ms = System.currentTimeMillis() - t0
            diagLogger?.info(DiagLog.TAG_REPO, "${logKeyForCache(key)}: jaringan ${ms}ms")
            val slowMs = if (key == "home" || key == "schedule") DiagLog.SLOW_HOME_MS else DiagLog.SLOW_SEARCH_MS
            if (ms > slowMs) {
                diagLogger?.warn(DiagLog.TAG_REPO, "${logKeyForCache(key)}: lambat (${ms}ms)")
            }
            cache[key] = CacheEntry(System.currentTimeMillis(), result)
            return result
        }
    }

    /**
     * Satu panggilan dengan aturan retry — SAMA seperti callWithRetry lama
     * (OkHttp Response), hanya sumbernya kini string JSON dari transport:
     * - 2xx → parse DI DALAM try: SankaEmptyResponseException (body
     *   kosong) ikut di-retry 3× seperti IOException transport;
     *   JsonSyntaxException (data rusak) langsung lolos tanpa retry —
     *   sama seperti converter Retrofit dulu.
     * - 429 → RateLimitException (TANPA retry, tanpa penundaan).
     * - 500–599 (scraper timeout) + IOException jaringan → retry maks 3×,
     *   backoff 2 dtk lalu 4 dtk.
     * - Selain itu → SankaHttpException ASLI dilempar ulang (bukan
     *   IOException) supaya toast bisa menulis alasannya
     *   (sankaErrorReason: "server menjawab 403"); 403/404 gagal cepat,
     *   tanpa retry.
     * CancellationException TIDAK ditangkap — pembatalan harus lolos.
     */
    private suspend fun <T> callWithRetry(
        endpoint: String,
        block: suspend () -> String,
        parse: (String) -> T
    ): T {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val raw = block()
                return parse(raw)
            } catch (e: RateLimitException) {
                // 429 — TIDAK PERNAH di-retry (PRD v2 §4.3: 3 pelanggaran =
                // BAN PERMANEN). Log ERROR supaya penolakan server terlihat.
                diagLogger?.error(DiagLog.TAG_REPO, "Sanka 429 ($endpoint)")
                throw e
            } catch (e: SankaHttpException) {
                if (e.statusCode in 500..599 && attempt < 3) {
                    delay(2_000L * attempt)
                    continue
                }
                if (e.statusCode in 500..599) {
                    diagLogger?.error(
                        DiagLog.TAG_REPO,
                        "Sanka $endpoint HTTP ${e.statusCode} setelah 3× retry"
                    )
                } else {
                    diagLogger?.error(
                        DiagLog.TAG_REPO,
                        "Sanka $endpoint HTTP ${e.statusCode}"
                    )
                }
                throw e
            } catch (e: JsonSyntaxException) {
                // Gagal parse = data rusak, bukan gangguan jaringan —
                // jangan retry (sama seperti converter Retrofit dulu).
                diagLogger?.error(DiagLog.TAG_REPO, "Sanka $endpoint respons rusak")
                throw e
            } catch (e: SankaEmptyResponseException) {
                // Body kosong — di-retry seperti IOException (perilaku lama),
                // tapi pesannya jujur: bukan "jaringan gagal".
                if (attempt >= 3) {
                    diagLogger?.error(
                        DiagLog.TAG_REPO,
                        "Sanka $endpoint respons kosong (3× retry)"
                    )
                    throw e
                }
                delay(2_000L * attempt)
                continue
            } catch (e: IOException) {
                if (attempt >= 3) {
                    diagLogger?.error(
                        DiagLog.TAG_REPO,
                        "Sanka $endpoint jaringan gagal (3× retry)"
                    )
                    throw e
                }
                delay(2_000L * attempt)
                continue
            }
        }
    }

    // ---- Katalog ----

    suspend fun home(): SankaHome = cached("home", TTL_HOME_MS) {
        // v2.0.7 #3: bukaan dingin — memori kosong, tapi disk mungkin
        // masih segar (TTL 10 menit). Pakai disk dulu (tanpa jaringan);
        // fetch jaringan HANYA bila disk juga basi/tidak ada. Fetch segar
        // yang dipaksa (setelah render dari disk) lewat homeFresh().
        homeDiskCached() ?: fetchHomeFromNetwork()
    }.also {
        // R3-4b: sinkron indeks donghua SEKALI per proses, di latar
        // belakang — fire-and-forget, tidak menahan render Beranda.
        launchDonghuaIndexSyncOnce()
    }

    /**
     * Fetch /home dari jaringan + tulis ke disk (v2.0.7 #3). Dipanggil
     * home() bila disk basi, dan homeFresh() bila UI meminta data segar.
     *
     * v2.0.15: GET api/home, TANPA amplop — field langsung di top-level
     * (featured, latestEpisodes, popularWeekly, ..., trendingToday).
     */
    private suspend fun fetchHomeFromNetwork(): SankaHome {
        // Raw disimpan di parse lambda (v2.0.4) supaya throwIfApiError +
        // cek daftar bisa memakai bodi yang sama.
        var lastRaw = ""
        val home = callWithRetry(
            "home",
            { transport.getJson("api/home") },
            { raw -> lastRaw = raw; parseJson(raw, SankaHome::class.java) }
        )
        throwIfApiError(lastRaw, "home")
        if (!hasHomeSections(home)) {
            val (status, message) = bodyStatusMessage(lastRaw)
            Log.e(TAG, "home: tanpa daftar (status=$status, message=$message); raw=${lastRaw.take(300)}")
            diagLogger?.warn(DiagLog.TAG_REPO, "home: tanpa daftar (status=$status, message=$message)")
            throw SankaApiErrorException(status, message)
        }
        writeHomeToDisk(lastRaw)
        return home
    }

    /**
     * Fetch /home SEGAR dari jaringan, mengabaikan cache memori + disk
     * (v2.0.7 #3). Dipakai Beranda: render dulu dari disk, lalu fetch
     * segar di belakang dan perbarui tampilan bila selesai. Hasilnya
     * ditulis ke memori + disk seperti fetch biasa.
     */
    suspend fun homeFresh(): SankaHome {
        val mutex = mutexFor("home")
        return mutex.withLock {
            // v2.0.9 item 4: homeFresh TIDAK lewat cached() — ukur di sini
            // (kalau tidak, fetch segar Beranda tidak pernah tercatat).
            val t0 = System.currentTimeMillis()
            val data = fetchHomeFromNetwork()
            val ms = System.currentTimeMillis() - t0
            diagLogger?.info(DiagLog.TAG_REPO, "home: jaringan ${ms}ms")
            if (ms > DiagLog.SLOW_HOME_MS) {
                diagLogger?.warn(DiagLog.TAG_REPO, "home: lambat (${ms}ms)")
            }
            cache["home"] = CacheEntry(System.currentTimeMillis(), data)
            data
        }
    }

    /**
     * Isi cache `home` DISK bila masih segar (TTL_HOME_MS dari
     * lastModified file) — baca + parse JSON di Dispatchers.IO (v2.0.7
     * #3). null = file tidak ada / basi / rusak (file rusak dihapus
     * supaya tidak dibaca ulang tiap bukaan). TIDAK PERNAH melempar —
     * kegagalan disk tidak boleh menggagalkan render Beranda.
     *
     * v2.0.15: file lama format Sanka (amplop status/data) TIDAK LAGI
     * home v11 — parse-nya menghasilkan home tanpa satu pun daftar,
     * dan itu dianggap RUSAK (dihapus) supaya bukaan pertama setelah
     * update langsung fetch jaringan, bukan menampilkan Beranda kosong.
     */
    suspend fun homeDiskCached(): SankaHome? {
        val file = homeDiskFile ?: return null
        val t0 = System.currentTimeMillis()
        val result = try {
            withContext(Dispatchers.IO) {
                if (!file.exists()) return@withContext null
                if (System.currentTimeMillis() - file.lastModified() >= TTL_HOME_MS) {
                    return@withContext null
                }
                val raw = file.readText()
                val parsed = parseJson(raw, SankaHome::class.java)
                if (!hasHomeSections(parsed)) {
                    Log.w(TAG, "Cache disk home format lama (tanpa daftar) — dihapus")
                    try { file.delete() } catch (_: Exception) { }
                    return@withContext null
                }
                parsed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cache disk home rusak / tidak bisa dibaca — diabaikan", e)
            // v2.0.9 item 4: cache disk rusak ikut ke Konsol (file dihapus
            // supaya tidak dibaca ulang tiap bukaan — perilaku lama).
            diagLogger?.warn(DiagLog.TAG_REPO, "home: cache disk rusak — dihapus")
            try {
                withContext(Dispatchers.IO) { file.delete() }
            } catch (ignored: Exception) {
            }
            null
        }
        if (result != null) {
            diagLogger?.info(
                DiagLog.TAG_REPO,
                "home: cache disk (${System.currentTimeMillis() - t0}ms)"
            )
        }
        return result
    }

    /**
     * Tulis JSON mentah /home ke disk (v2.0.7 #3) — best-effort: gagal
     * tulis (penyimpanan penuh, dsb.) hanya di-Log.w, TIDAK menggagalkan
     * fetch yang sudah berhasil.
     *
     * v2.0.10 M-3 (Cari Bug v2.0.7): tulis ATOMIK — tulis dulu ke file
     * sementara di folder yang sama, lalu `renameTo` ke nama akhir.
     * Rename dalam satu filesystem bersifat atomik, jadi pembaca TIDAK
     * PERNAH melihat file setengah tertulis (dulu: `writeText` langsung
     * ke file akhir — crash tepat di tengah tulis merusak cache).
     * Bila rename gagal, file sementara dihapus dan cache lama tetap
     * dipakai (perilaku best-effort dipertahankan).
     */
    private suspend fun writeHomeToDisk(raw: String) {
        val file = homeDiskFile ?: return
        try {
            withContext(Dispatchers.IO) {
                val tmp = java.io.File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(raw)
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    Log.w(TAG, "Gagal memindahkan cache disk home — diabaikan")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gagal menulis cache disk home — diabaikan", e)
        }
    }

    // ---- Indeks donghua (R3-4b) ----
    //
    // Daftar donghua lengkap dari /api/anime?genre=donghua (paginasi
    // sampai habis — 12 halaman × 24 = 277 judul per 02 Des 2026),
    // disimpan sebagai himpunan SLUG di cache disk (TTL 7 hari) +
    // memori. Dipakai penyaring (visibleScheduleItems / visibleEpisodes /
    // visibleAnimes) lewat parameter extraDonghuaSlugs — menutup celah
    // slug-matching: judul donghua yang TIDAK ADA di daftar home tetap
    // disaring bila slug-nya ada di indeks. TIDAK PERNAH di jalur
    // render: sinkron berjalan di latar belakang (sekali per proses,
    // dari home()), gagal → cache lama dipakai (fail-open tampilan,
    // fail-closed untuk donghua yang sudah dikenal). TIDAK ADA fetch
    // /detail per item — disiplin rate limit tetap.

    /** Scope latar belakang repo — hanya untuk sinkron indeks donghua.
     *  Repo hidup selama proses (singleton aplikasi), jadi tidak ada
     *  pekerjaan yang tertinggal saat Activity mati. */
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * File cache disk indeks donghua — diturunkan dari file cache home
     * (satu folder filesDir yang sama) supaya konstruktor tidak berubah
     * dan AnimeloversApp tidak perlu disentuh. null = tanpa disk
     * (suite uji) → indeks kosong.
     */
    private val donghuaIndexFile: File?
        get() = homeDiskFile?.parentFile?.let { File(it, DONGHUA_INDEX_FILE_NAME) }

    /** Himpunan slug donghua di memori (null = belum dibaca dari disk). */
    @Volatile
    private var donghuaIndex: Set<String>? = null

    /** Sinkron indeks sudah diluncurkan sekali di proses ini? */
    private val donghuaSyncLaunched = AtomicBoolean(false)

    /** Isi file cache disk indeks donghua. */
    private data class DonghuaIndexFile(
        @SerializedName("slugs") val slugs: List<String>? = null
    )

    /**
     * Himpunan slug donghua dari cache disk — dibaca sekali lalu
     * disimpan di memori. Cache BASI pun dipakai (daftar genre berubah
     * pelan; donghua yang sudah dikenal tetap disembunyikan sampai
     * sinkron berhasil). File tidak ada / rusak → kosong (file rusak
     * dihapus supaya tidak dibaca ulang). TIDAK PERNAH melempar.
     */
    fun donghuaIndexSlugs(): Set<String> {
        donghuaIndex?.let { return it }
        val loaded = loadDonghuaIndexFromDisk()
        donghuaIndex = loaded
        return loaded
    }

    /** Baca file cache disk indeks donghua (sekali, tanpa TTL — TTL
     *  hanya menentukan perlu-tidaknya sinkron, bukan pemakaian). */
    private fun loadDonghuaIndexFromDisk(): Set<String> {
        val file = donghuaIndexFile ?: return emptySet()
        return try {
            if (!file.exists()) return emptySet()
            val raw = file.readText()
            val parsed = gson.fromJson(raw, DonghuaIndexFile::class.java)
                ?: return emptySet()
            parsed.slugs.orEmpty().filter { it.isNotBlank() }.toSet()
        } catch (e: Exception) {
            Log.w(TAG, "Indeks donghua rusak — diabaikan", e)
            diagLogger?.warn(DiagLog.TAG_REPO, "donghua: indeks disk rusak — dihapus")
            try {
                file.delete()
            } catch (_: Exception) {
            }
            emptySet()
        }
    }

    /** Cache disk indeks masih segar (TTL 7 hari dari lastModified)? */
    private fun isDonghuaIndexFresh(): Boolean {
        val file = donghuaIndexFile ?: return false
        return file.exists() &&
            System.currentTimeMillis() - file.lastModified() < TTL_DONGHUA_INDEX_MS
    }

    /**
     * Sinkronisasi latar belakang indeks donghua: ambil SEMUA halaman
     * /api/anime?genre=donghua BERURUTAN (satu halaman demi satu
     * halaman — throttle transport 1,4 dtk berlaku; 12 halaman ≈ 17
     * dtk), simpan slug ke cache disk. Dijalankan sekali per proses;
     * gagal apa pun → cache lama dipakai, tampilan tidak rusak.
     * 429 → RateLimitException dari callWithRetry → ditangkap di sini
     * (warn, bukan toast — sinkron latar belakang tidak boleh
     * mengganggu pengguna).
     */
    suspend fun syncDonghuaIndex() {
        // Muat dulu dari disk supaya tampilan langsung memakai indeks
        // lama selagi sinkron berjalan.
        donghuaIndexSlugs()
        if (donghuaIndexFile == null) return
        if (isDonghuaIndexFresh()) return
        try {
            val slugs = mutableSetOf<String>()
            var page = 1
            var totalPages = 1
            while (page <= totalPages && page <= DONGHUA_INDEX_MAX_PAGES) {
                val pageData = callWithRetry(
                    "genre-donghua",
                    { transport.getJson("api/anime?genre=$DONGHUA_GENRE_SLUG&page=$page") },
                    { raw -> parsePageList(raw, SankaAnime::class.java) }
                )
                totalPages = pageData.totalPages ?: 1
                pageData.data.orEmpty()
                    .mapNotNull { it.slug?.takeIf { s -> s.isNotBlank() } }
                    .forEach { slugs += it }
                page++
            }
            if (slugs.isEmpty()) {
                diagLogger?.warn(
                    DiagLog.TAG_REPO,
                    "donghua: sinkron kosong — cache lama dipakai"
                )
                return
            }
            donghuaIndex = slugs
            writeDonghuaIndexToDisk(slugs)
            diagLogger?.info(
                DiagLog.TAG_REPO,
                "donghua: indeks ${slugs.size} judul (${page - 1} halaman)"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fail-open: cache lama tetap dipakai, tampilan tidak rusak.
            diagLogger?.warn(
                DiagLog.TAG_REPO,
                "donghua: sinkron gagal (${DiagError.describe(e)}) — cache lama dipakai"
            )
        }
    }

    /**
     * Tulis indeks donghua ke disk — ATOMIK seperti writeHomeToDisk
     * (file sementara + rename). Best-effort: gagal tulis hanya
     * di-Log.w, tidak menggagalkan apa pun.
     */
    private suspend fun writeDonghuaIndexToDisk(slugs: Set<String>) {
        val file = donghuaIndexFile ?: return
        try {
            withContext(Dispatchers.IO) {
                val raw = gson.toJson(DonghuaIndexFile(slugs.sorted()))
                val tmp = java.io.File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(raw)
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    Log.w(TAG, "Gagal memindahkan cache disk indeks donghua — diabaikan")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gagal menulis cache disk indeks donghua — diabaikan", e)
        }
    }

    /** Luncurkan sinkron indeks donghua SEKALI per proses (R3-4b) —
     *  fire-and-forget, tidak menahan render. */
    private fun launchDonghuaIndexSyncOnce() {
        if (donghuaIndexFile == null) return
        if (!donghuaSyncLaunched.compareAndSet(false, true)) return
        bgScope.launch { syncDonghuaIndex() }
    }

    suspend fun terbaru(page: Int = 1): List<SankaEpisodeItem> =
        cached("terbaru:$page", TTL_SEARCH_MS) {
            val pageData = callWithRetry(
                "terbaru",
                { transport.getJson("api/episodes/latest?page=$page&limit=15&feed=anime") },
                { raw -> parsePageList(raw, SankaEpisodeItem::class.java) }
            )
            pageData.data ?: emptyList()
        }

    suspend fun search(query: String, page: Int = 1): List<SankaAnime> =
        cached("search:$query:$page", TTL_SEARCH_MS) {
            val pageData = callWithRetry(
                // v2.0.10 #6: endpoint membawa query (maks 40 karakter) —
                // bila search gagal, baris log langsung menunjukkan query
                // apa yang gagal (video v2.0.9: "one piece" gagal sekali
                // tanpa jejak query).
                searchEndpointLabel(query),
                { transport.getJson("api/anime?q=${encodeSegment(query)}&page=$page") },
                { raw -> parsePageList(raw, SankaAnime::class.java) }
            )
            // v2.0.6 #3: urutan server bukan relevansi — sortir di sini
            // (sebelum diserahkan ke UI + sebelum di-cache) supaya judul
            // utama selalu di atas, movie/special di bawah.
            sortSearchResults(query, pageData.data ?: emptyList())
        }

    /**
     * Isi cache `home` bila masih segar (TTL_HOME_MS) — TANPA jaringan,
     * tanpa menyentuh throttle. Dipakai Beranda v2.0.6 #7 (render dari
     * cache dulu sambil fetch segar di belakang). null = belum ada /
     * sudah basi → jalur fetch biasa.
     */
    fun homeCached(): SankaHome? {
        val entry = cache["home"] ?: return null
        if (System.currentTimeMillis() - entry.atMs >= TTL_HOME_MS) return null
        return entry.value as? SankaHome
    }

    // ---- Jadwal tayang (v2.0.14 — fitur baru; v2.0.15: sumber v11) ----
    //
    // GET api/schedule — {days: [{day, items: [...]}]} — 7 hari
    // (Senin–Minggu, 77 judul pada data 02 Des). Aturan retry + cache
    // SAMA persis dengan /home: 429 → RateLimitException TANPA retry;
    // 5xx/IO → maks 3× backoff 2 dtk/4 dtk; JsonSyntaxException →
    // langsung lolos tanpa retry; body {"status":"error"} →
    // SankaApiErrorException. TTL = TTL_HOME_MS (10 menit), cache
    // MEMORI saja — tidak ada cache disk untuk jadwal di v1 (Beranda
    // punya home_cache.json; jadwal cukup cache memori — section ikut
    // me-refresh tiap bukaan baru setelah 10 menit).

    /** Fetch /schedule dari jaringan (dipakai schedule() + scheduleFresh()). */
    private suspend fun fetchScheduleFromNetwork(): List<SankaScheduleDay> {
        var lastRaw = ""
        val response = callWithRetry(
            "schedule",
            { transport.getJson("api/schedule") },
            { raw -> lastRaw = raw; parseJson(raw, SankaScheduleResponse::class.java) }
        )
        throwIfApiError(lastRaw, "schedule")
        return response.days ?: emptyList()
    }

    /** Jadwal tayang (cache memori 10 menit, dedup Mutex per kunci). */
    suspend fun schedule(): List<SankaScheduleDay> = cached("schedule", TTL_HOME_MS) {
        fetchScheduleFromNetwork()
    }

    /**
     * Fetch jadwal SEGAR dari jaringan, mengabaikan cache memori
     * (cermin homeFresh()). Dipakai Beranda: bila home tadi dari
     * disk/memori-basi, jadwal ikut diambil segar.
     */
    suspend fun scheduleFresh(): List<SankaScheduleDay> {
        val mutex = mutexFor("schedule")
        return mutex.withLock {
            val t0 = System.currentTimeMillis()
            val data = fetchScheduleFromNetwork()
            val ms = System.currentTimeMillis() - t0
            diagLogger?.info(DiagLog.TAG_REPO, "schedule: jaringan ${ms}ms")
            if (ms > DiagLog.SLOW_HOME_MS) {
                diagLogger?.warn(DiagLog.TAG_REPO, "schedule: lambat (${ms}ms)")
            }
            cache["schedule"] = CacheEntry(System.currentTimeMillis(), data)
            data
        }
    }

    /**
     * Isi cache `schedule` bila masih segar (TTL_HOME_MS) — TANPA
     * jaringan, tanpa menyentuh throttle. null = belum ada / sudah
     * basi → jalur fetch biasa.
     */
    @Suppress("UNCHECKED_CAST")
    fun scheduleCached(): List<SankaScheduleDay>? {
        val entry = cache["schedule"] ?: return null
        if (System.currentTimeMillis() - entry.atMs >= TTL_HOME_MS) return null
        return entry.value as? List<SankaScheduleDay>
    }

    /**
     * Saring slot jadwal mingguan (WeeklySlot tidak membawa genre):
     * cocokkan `slug` ke daftar ber-genre di respons home yang sama
     * (SEMUA daftar — R3-4a) + himpunan slug donghua tambahan
     * (indeks latar belakang — R3-4b, default dari cache disk).
     * Donghua SELALU disaring (v2.0.7 #10); Ecchi disaring bila
     * gerbang terkunci. Cermin visibleEpisodes — fungsi yang sama
     * dipakai preview Beranda + halaman Jadwal penuh.
     *
     * Celah slug-matching yang lama (item yang slug-nya TIDAK ada di
     * daftar home lolos tampil) kini DITUTUP indeks donghua: slug
     * donghua yang tidak ada di home tetap disaring bila ada di indeks.
     * Sisa jendela: donghua yang belum masuk indeks DAN tidak ada di
     * home masih bisa lolos sekali sampai sinkron pertama selesai.
     * Tanpa fetch /detail per item — itu melanggar disiplin rate limit.
     *
     * `extraDonghuaSlugs` HANYA berisi slug donghua — jangan diisi
     * slug Ecchi: Ecchi di sini tetap menghormati ecchiUnlocked.
     */
    fun visibleScheduleItems(
        items: List<WeeklySlot>,
        home: SankaHome,
        ecchiUnlocked: Boolean,
        extraDonghuaSlugs: Set<String> = donghuaIndexSlugs()
    ): List<WeeklySlot> {
        // R3-4a: kolam dari SEMUA daftar home (allAnime) — `home.popular`
        // hanya satu daftar popular dan membuang popularMonthly/AllTime.
        val hiddenSlugs = home.allAnime
            .filter { isDonghua(it) || (!ecchiUnlocked && isEcchi(it)) }
            .mapNotNull { it.slug }
            .toSet() + extraDonghuaSlugs
        return items.filterNot { it.slug in hiddenSlugs }
    }

    /**
     * Peta slug → status ("Ongoing"/"Completed"/...) dari daftar
     * ber-genre di respons home yang sama — untuk badge status kartu
     * preview jadwal (payload jadwal tidak membawa status). Slug yang
     * tidak ada di daftar home → tidak ada entri → badge disembunyikan
     * (JANGAN hardcode "Ongoing").
     */
    fun homeStatusBySlug(home: SankaHome): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        // R3-4a: peta status dari SEMUA daftar home (allAnime).
        val all = home.allAnime
        for (anime in all) {
            val slug = anime.slug ?: continue
            val status = anime.status?.takeIf { it.isNotBlank() } ?: continue
            map.putIfAbsent(slug, status)
        }
        return map
    }

    suspend fun genre(slug: String, page: Int = 1): List<SankaAnime> =
        cached("genre:$slug:$page", TTL_SEARCH_MS) {
            val pageData = callWithRetry(
                "genre",
                { transport.getJson("api/anime?genre=${encodeSegment(slug)}&page=$page") },
                { raw -> parsePageList(raw, SankaAnime::class.java) }
            )
            pageData.data ?: emptyList()
        }

    /**
     * Detail anime (cache memori 10 menit, dedup Mutex per kunci).
     *
     * v2.0.15: GET api/anime/{slug} → {anime, genres, episodes[],
     * batchDownloads}. Bentuk v11 BERSARANG — dirakit ke SankaDetail di
     * sini (bukan di-parse langsung): `anime` + `genres` + `episodes`
     * tingkat atas digabung jadi satu SankaDetail. `batchDownloads`
     * tidak dipetakan (tidak dipakai UI mana pun).
     */
    suspend fun detail(slug: String): SankaDetail = cached("detail:$slug", TTL_DETAIL_MS) {
        var lastRaw = ""
        val response = callWithRetry(
            "detail",
            { transport.getJson("api/anime/${encodeSegment(slug)}") },
            { raw -> lastRaw = raw; parseJson(raw, V11DetailResponse::class.java) }
        )
        throwIfApiError(lastRaw, "detail")
        val anime = response.anime
        if (anime == null) {
            val (status, message) = bodyStatusMessage(lastRaw)
            Log.e(TAG, "detail: tanpa anime (status=$status, message=$message); raw=${lastRaw.take(300)}")
            diagLogger?.warn(DiagLog.TAG_REPO, "detail: tanpa anime (status=$status, message=$message)")
            throw SankaApiErrorException(status, message)
        }
        anime.copy(
            genres = response.genres ?: anime.genres,
            episodes = response.episodes ?: anime.episodes
        )
    }

    /** Episode: TANPA cache (URL sumber kedaluwarsa) — ambil segar tiap putar. */
    suspend fun episode(slug: String): SankaEpisodeData {
        var lastRaw = ""
        val response = callWithRetry(
            "episode",
            { transport.getJson("api/episodes/${encodeSegment(slug)}") },
            { raw -> lastRaw = raw; parseJson(raw, V11EpisodeResponse::class.java) }
        )
        throwIfApiError(lastRaw, "episode")
        return response.toEpisodeData()
    }

    /**
     * Mirror episode (GET api/episodes/{slug}/mirrors) — best-effort:
     * daftar mirror menduplikasi sources[] (URL yang sama), jadi
     * kegagalan endpoint ini TIDAK BOLEH menggagalkan pemutaran.
     * Pemain memanggilnya lewat PlayerRepository.resolve() yang
     * menelan exception (termasuk 429) dan memakai sources[] bila
     * mirror kosong. TANPA cache (sama seperti episode()).
     */
    suspend fun episodeMirrors(slug: String): List<SankaMirror> {
        var lastRaw = ""
        val response = callWithRetry(
            "episodeMirrors",
            { transport.getJson("api/episodes/${encodeSegment(slug)}/mirrors") },
            { raw -> lastRaw = raw; parseJson(raw, V11MirrorsResponse::class.java) }
        )
        throwIfApiError(lastRaw, "episodeMirrors")
        return response.mirrors ?: emptyList()
    }

    // ---- Gerbang Ecchi (kunci ketiganya: Ecchi + Erotica + Hentai) ----
    // ---- + Sembunyikan donghua total (v2.0.7 #10) ----

    fun isEcchi(anime: SankaAnime): Boolean =
        Constants.LOCKED_GENRES.any { locked ->
            anime.genreSlugs.any { it.equals(locked, ignoreCase = true) }
        }

    fun isEcchi(detail: SankaDetail): Boolean =
        Constants.LOCKED_GENRES.any { locked ->
            detail.genreSlugs.any { it.equals(locked, ignoreCase = true) }
        }

    /**
     * Donghua (v2.0.7 #10 — keputusan Faygo: "Semua donghua kamu
     * sembunyikan total"): genre slug "donghua" (atau nama genre
     * "Donghua"). Dicocokkan seperti isEcchi — slug dulu, nama sebagai
     * lapis kedua (Sanka kadang hanya mengisi salah satunya).
     * JUJUR: ini hanya menyembunyikan tampilan di aplikasi kita — tidak
     * menghapus dari katalog Sanka (server mereka, bukan milik kita).
     * Tanpa tombol pengalih: donghua tidak pernah tampil di Beranda,
     * Jelajahi, maupun pencarian. Riwayat/Favorit milik pengguna sendiri
     * TIDAK disaring (bukan katalog).
     */
    fun isDonghua(anime: SankaAnime): Boolean =
        anime.genreSlugs.any { it.equals("donghua", ignoreCase = true) } ||
            anime.genres.orEmpty().any { it.name?.equals("Donghua", ignoreCase = true) == true }

    fun isDonghua(detail: SankaDetail): Boolean =
        detail.genreSlugs.any { it.equals("donghua", ignoreCase = true) } ||
            detail.genres.orEmpty().any { it.name?.equals("Donghua", ignoreCase = true) == true }

    /**
     * Daftar anime yang boleh tampil — donghua SELALU disaring (v2.0.7
     * #10, tanpa pengecualian), Ecchi disaring bila gerbang terkunci.
     * `extraDonghuaSlugs` = indeks donghua latar belakang (R3-4b):
     * judul donghua yang genrenya kosong / tidak ada di home tetap
     * disaring bila slug-nya ada di indeks. HANYA berisi slug donghua.
     */
    fun visibleAnimes(
        list: List<SankaAnime>,
        ecchiUnlocked: Boolean,
        extraDonghuaSlugs: Set<String> = donghuaIndexSlugs()
    ): List<SankaAnime> =
        list.filterNot {
            isDonghua(it) || it.slug in extraDonghuaSlugs ||
                (!ecchiUnlocked && isEcchi(it))
        }

    /**
     * Saring item episode terbaru (SankaEpisodeItem tidak membawa genre):
     * cocokkan `animeSlug` ke daftar ber-genre di respons home yang sama
     * (SEMUA daftar — R3-4a) + indeks donghua (R3-4b).
     * Donghua SELALU disaring (v2.0.7 #10); Ecchi disaring bila gerbang
     * terkunci.
     *
     * Celah slug-matching yang lama (anime yang TIDAK ada di daftar home
     * lolos) kini DITUTUP indeks donghua — sama seperti
     * visibleScheduleItems. Tanpa fetch /detail per item — itu melanggar
     * disiplin rate limit (satu item = satu request Sanka).
     */
    fun visibleEpisodes(
        items: List<SankaEpisodeItem>,
        home: SankaHome,
        ecchiUnlocked: Boolean,
        extraDonghuaSlugs: Set<String> = donghuaIndexSlugs()
    ): List<SankaEpisodeItem> {
        // R3-4a: kolam dari SEMUA daftar home (allAnime) — `home.popular`
        // hanya satu daftar popular dan membuang popularMonthly/AllTime.
        val hiddenSlugs = home.allAnime
            .filter { isDonghua(it) || (!ecchiUnlocked && isEcchi(it)) }
            .mapNotNull { it.slug }
            .toSet() + extraDonghuaSlugs
        return items.filterNot { it.animeSlug in hiddenSlugs }
    }

    // Item episode tidak membawa genre — penyaringan Ecchi terjadi di
    // Detail (overlay kunci), bukan di daftar episode terbaru.

    // ---- Riwayat (tabel `video`, kunci idtitle = slug Sanka) ----

    suspend fun getHistory(): List<VideoEntity> = videoDao.getAll()

    suspend fun getHistoryForTitle(slug: String): VideoEntity? =
        videoDao.getByTitle(slug)

    suspend fun deleteHistory(idui: Int) = videoDao.deleteById(idui)

    suspend fun deleteHistoryForTitle(slug: String) =
        videoDao.deleteByTitle(slug)

    /**
     * Simpan / perbarui posisi tonton (aturan asli: posisi − 30 detik saat
     * keluar player, dihitung pemanggil). Entri riwayat dibuat bila belum
     * ada; judul/poster diperbarui tiap simpan.
     */
    suspend fun saveResume(
        slug: String,
        title: String,
        poster: String,
        episode: Int,
        positionMs: Long
    ) {
        val existing = videoDao.getByTitle(slug)
        if (existing == null) {
            videoDao.insert(
                VideoEntity(
                    idtitle = slug,
                    title = title,
                    idposter = poster,
                    idepisode = episode.toString(),
                    idsecond = positionMs,
                    waktu = System.currentTimeMillis()
                )
            )
        } else {
            videoDao.update(
                existing.copy(
                    title = title,
                    idposter = poster,
                    idepisode = episode.toString(),
                    idsecond = positionMs,
                    waktu = System.currentTimeMillis()
                )
            )
        }
    }

    // ---- Favorit (tabel `favorite`, kunci idtitle = slug Sanka) ----

    suspend fun getFavorites(): List<FavoriteEntity> = favoriteDao.getAll()

    suspend fun isFavorite(slug: String): Boolean = favoriteDao.exists(slug)

    suspend fun toggleFavorite(anime: SankaAnime): Boolean {
        val slug = anime.slug ?: return false
        val isFavorite = favoriteDao.exists(slug)
        if (isFavorite) {
            favoriteDao.deleteByTitle(slug)
        } else {
            favoriteDao.insert(
                FavoriteEntity(
                    idtitle = slug,
                    title = anime.displayTitle,
                    idposter = anime.posterUrl,
                    waktu = System.currentTimeMillis()
                )
            )
        }
        return !isFavorite
    }

    // ---- Bungkus respons v11 (privat — bukan model publik) ----
    //
    // Bentuk v11 BERSARANG (detail + episode) tidak dipetakan langsung ke
    // SankaDetail/SankaEpisodeData — bungkus ini menahan field tingkat
    // atasnya, lalu detail()/episode() merakit model publik darinya.
    // SankaEpisodeData.anime bertipe SankaAnime (ringkasan) — field
    // `anime` v11 yang lengkap (termasuk synopsis) tetap masuk karena
    // SankaAnime memuat semua field itu (berlebih tidak masalah).

    /** GET api/anime/{slug} → {anime, genres, episodes[], batchDownloads}. */
    private data class V11DetailResponse(
        @SerializedName("anime") val anime: SankaDetail? = null,
        @SerializedName("genres") val genres: List<SankaGenre>? = null,
        @SerializedName("episodes") val episodes: List<SankaDetailEpisode>? = null,
        @SerializedName("batchDownloads") val batchDownloads: List<JsonObject>? = null
    )

    /** GET api/episodes/{slug}/mirrors → {mirrors: [...]}. */
    private data class V11MirrorsResponse(
        @SerializedName("mirrors") val mirrors: List<SankaMirror>? = null
    )

    /**
     * GET api/episodes/{slug} → {episode, anime, genres, sources,
     * downloads, prev, next, episodeList}.
     */
    private data class V11EpisodeResponse(
        @SerializedName("episode") val episode: V11EpisodeItem? = null,
        @SerializedName("anime") val anime: SankaAnime? = null,
        @SerializedName("genres") val genres: List<SankaGenre>? = null,
        @SerializedName("sources") val sources: List<SankaSourceItem>? = null,
        @SerializedName("downloads") val downloads: List<JsonObject>? = null,
        @SerializedName("prev") val prev: SankaPrevNext? = null,
        @SerializedName("next") val next: SankaPrevNext? = null,
        // episodeList v11: [{slug, number (ANGKA), title, cover, views,
        // releasedAt}] — SankaEpisodeListItem sudah memakai kunci
        // "number" + title, jadi dipetakan langsung tanpa bungkus baru.
        @SerializedName("episodeList") val episodeList: List<SankaEpisodeListItem>? = null
    ) {
        /**
         * Rakit SankaEpisodeData (model publik — dipakai
         * PlayerRepository + EpisodeActivity): judul episode diambil
         * dari episodeList bila title null (v11 tidak mengisi title
         * episode), lalu "<judul anime> Episode <n>".
         *
         * `number` v11 ANGKA → episodeRaw dibangun sebagai JsonPrimitive
         * angka supaya episodeNumber (asLenientInt) bekerja seperti
         * dulu. `mirrors` diisi PlayerRepository (endpoint terpisah).
         */
        fun toEpisodeData(): SankaEpisodeData {
            val ep = episode
            val number = ep?.number ?: 0
            val animeTitle = anime?.displayTitle ?: ""
            val title = ep?.title?.takeIf { it.isNotBlank() }
                ?: episodeList?.firstOrNull { it.number == number }?.title?.takeIf { it.isNotBlank() }
                ?: if (animeTitle.isNotBlank()) "$animeTitle Episode $number" else ""
            return SankaEpisodeData(
                title = title,
                episodeRaw = JsonPrimitive(number),
                slug = ep?.slug,
                detailSlug = anime?.slug,
                animeSlug = anime?.slug,
                animeTitle = animeTitle,
                prevEpisode = prev?.slug,
                nextEpisode = next?.slug,
                prev = prev,
                next = next,
                defaultIframe = null,
                mirrors = emptyList(),
                sources = sources ?: emptyList(),
                anime = anime,
                episodeList = episodeList ?: emptyList()
            )
        }
    }

    /** episode v11: {id, slug, number (ANGKA), title (null), cover, views}. */
    private data class V11EpisodeItem(
        @SerializedName("id") val id: Int? = null,
        @SerializedName("slug") val slug: String? = null,
        @SerializedName("number") val number: Int? = null,
        @SerializedName("title") val title: String? = null,
        @SerializedName("cover") val cover: String? = null,
        @SerializedName("views") val views: Int? = null
    )
}
