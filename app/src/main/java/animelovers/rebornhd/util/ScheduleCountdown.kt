package animelovers.rebornhd.util

import animelovers.rebornhd.data.model.SankaScheduleDay
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Logika hitung mundur jadwal tayang (v2.0.14; v2.0.15: jadwal MINGGUAN)
 * — FUNGSI MURNI, tanpa import Android (harness mengompilasinya dengan
 * kotlinc JVM polos, seperti KillSwitchLogic.kt).
 *
 * Zona WAJIB Asia/Jakarta secara eksplisit (ikuti pola
 * KillSwitchLogic.ZONE_ID) — BUKAN zona default perangkat. Label hari
 * server sudah terverifikasi = hari WIB dari `time`.
 *
 * JADWAL MINGGUAN (v2.0.15 — keputusan Faygo, "pokoknya ikut
 * Animekompi"): server hanya memberi `time` = jam tayang TERAKHIR +
 * label hari. Slot tayang BERIKUTNYA dihitung dari hari + jam WIB
 * item itu, berulang tiap minggu: slot = kemunculan berikutnya dari
 * (label hari, jam:menit WIB) setelah `nowMs`; bila kemunculan minggu
 * ini sudah lewat, geser +7 hari. Nomor episode slot = episode
 * tercatat + jumlah minggu penuh antara waktu tercatat dan slot
 * (slot minggu ini = episode tercatat; minggu depan = +1; dst.).
 * Detik dibuang — website hanya menampilkan jam:menit.
 *
 * Item yang jam tayangnya sudah lewat TIDAK DITAMPILKAN di mana pun
 * (bukan lagi teks kedaluwarsa) — ia hilang dari list saat countdown
 * mencapai 0, dan slot minggu depannya langsung muncul (countdown
 * ~7 hari, episode +1). TIDAK PERNAH ada hitung mundur negatif, TIDAK
 * PERNAH ada teks penanda kedaluwarsa.
 *
 * Keterbatasan yang diterima (bukan bug): hitung mundur memakai jam
 * perangkat (System.currentTimeMillis()). Bila jam HP salah, hitung
 * mundurnya salah sebesar itu juga — tidak ada sinkron jam server di v1.
 */

/** Hari Senin–Minggu — urutan DASAR halaman Jadwal; tampilannya
 *  diputar mulai hari ini lewat rotatedWeekdays (R3-1). */
val SCHEDULE_WEEKDAYS: List<String> =
    listOf("Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu")

/** Zona jam jadwal — WIB, eksplisit (bukan zona default perangkat). */
val SCHEDULE_ZONE_ID: ZoneId = ZoneId.of("Asia/Jakarta")

/** Satu minggu dalam ms. */
const val WEEK_MS: Long = 7L * 24 * 60 * 60 * 1000

/** Batas basi: waktu tercatat lebih dari 28 hari lalu → tanpa slot. */
const val SCHEDULE_STALE_MS: Long = 28L * 24 * 60 * 60 * 1000

private val DAY_OF_WEEK_BY_LABEL: Map<String, DayOfWeek> = mapOf(
    "Senin" to DayOfWeek.MONDAY,
    "Selasa" to DayOfWeek.TUESDAY,
    "Rabu" to DayOfWeek.WEDNESDAY,
    "Kamis" to DayOfWeek.THURSDAY,
    "Jumat" to DayOfWeek.FRIDAY,
    "Sabtu" to DayOfWeek.SATURDAY,
    "Minggu" to DayOfWeek.SUNDAY
)

/** Balikan peta di atas — label hari WIB dari satu waktu tersimpan. */
private val LABEL_BY_DAY_OF_WEEK: Map<DayOfWeek, String> =
    DAY_OF_WEEK_BY_LABEL.entries.associate { (label, day) -> day to label }

/**
 * Label hari WIB (Senin..Minggu) dari satu epoch-ms — dipakai fallback
 * bila label `day` server hilang/tidak dikenal (SCH-58).
 */
fun dayLabelOf(storedTimeMs: Long): String {
    val day = Instant.ofEpochMilli(storedTimeMs).atZone(SCHEDULE_ZONE_ID).dayOfWeek
    return LABEL_BY_DAY_OF_WEEK[day] ?: "Senin"
}

/**
 * Parse `time` ISO-8601 UTC (akhiran Z, boleh ada/tanpa pecahan detik)
 * menjadi epoch-ms. Gagal/blank/null → null (JANGAN melempar).
 */
fun parseAirTimeMs(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    return try {
        Instant.parse(iso.trim()).toEpochMilli()
    } catch (e: Exception) {
        null
    }
}

/**
 * Format sisa waktu menjadi `"<h>h <j>j <m>m <d>d"` (persis contoh
 * Faygo: 612286000 → "7h 2j 4m 46d"). Selalu keempat satuan (termasuk
 * nol), tanpa nol di depan. Detik dibulatkan ke bawah (999 ms →
 * "0h 0j 0m 0d", bukan null).
 *
 * `remainingMs <= 0` → null — PENANDA INTERNAL "kedaluwarsa" yang
 * dipakai logika filter/hapus; null TIDAK PERNAH dipetakan ke teks
 * apa pun di UI (bila lolos sampai adapter, countdown disembunyikan).
 * TIDAK PERNAH ada hitung mundur negatif.
 */
fun formatCountdown(remainingMs: Long): String? {
    if (remainingMs <= 0) return null
    val totalSeconds = remainingMs / 1_000
    val d = totalSeconds / 86_400
    val h = (totalSeconds % 86_400) / 3_600
    val m = (totalSeconds % 3_600) / 60
    val s = totalSeconds % 60
    return "${d}h ${h}j ${m}m ${s}d"
}

/**
 * Slot tayang BERIKUTNYA (epoch-ms, WIB) dari satu item jadwal:
 * kemunculan berikutnya dari (label hari, jam:menit WIB waktu
 * tercatat) setelah `nowMs`. Bila kemunculan minggu ini sudah lewat
 * (termasuk TEPAT di `nowMs` — countdown 0 = sudah tayang = hilang),
 * geser +7 hari. Detik waktu tercatat dibuang.
 *
 * Label hari MENANG atas hari dari `time` tersimpan bila keduanya
 * berbeda (SCH-57); bila label hilang/tidak dikenal, hari diambil
 * dari `time` tersimpan (SCH-58).
 *
 * null = tidak ada slot: waktu tercatat lebih dari 28 hari lalu
 * (SCHEDULE_STALE_MS — data terlalu tua untuk dipercaya masih tayang
 * tiap minggu).
 */
fun nextSlotMs(storedTimeMs: Long, dayLabel: String?, nowMs: Long): Long? {
    if (nowMs - storedTimeMs > SCHEDULE_STALE_MS) return null
    val zone = SCHEDULE_ZONE_ID
    val targetDay = dayLabel?.trim()?.let { DAY_OF_WEEK_BY_LABEL[it] }
        ?: Instant.ofEpochMilli(storedTimeMs).atZone(zone).dayOfWeek
    val stored = Instant.ofEpochMilli(storedTimeMs).atZone(zone).toLocalDateTime()
    val timeOfDay = LocalTime.of(stored.hour, stored.minute)
    var date = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val daysUntil = (targetDay.value - date.dayOfWeek.value + 7) % 7
    date = date.plusDays(daysUntil.toLong())
    var candidate = ZonedDateTime.of(date, timeOfDay, zone).toInstant().toEpochMilli()
    if (candidate <= nowMs) candidate += WEEK_MS
    return candidate
}

/**
 * Nomor episode untuk satu slot: episode tercatat + jumlah minggu
 * PENUH antara waktu tercatat dan slot. Slot minggu ini (slot ==
 * waktu tercatat) = episode tercatat; slot minggu depan = +1;
 * dua minggu = +2. Slot sebelum waktu tercatat (data masa depan
 * yang janggal) → +0 (JANGAN negatif).
 *
 * Detik waktu tercatat DIBUANG dulu (dipotong ke menit): website
 * hanya menampilkan jam:menit, dan slot dibangun dari jam:menit itu.
 * Tanpa ini, tersimpan "12:04:35" → slot "12:04:00" seminggu
 * kemudian hanya berselisih 7 hari kurang 35 detik = 0 minggu penuh
 * (episode tidak naik — SALAH; kasus live 02 Des: 169 harus jadi
 * 170, 14 jadi 15).
 */
fun slotEpisodeNumber(storedEpisode: Int, storedTimeMs: Long, slotMs: Long): Int {
    val storedMinuteMs = storedTimeMs / 60_000L * 60_000L
    val weeks = ((slotMs - storedMinuteMs) / WEEK_MS).coerceAtLeast(0L)
    return storedEpisode + weeks.toInt()
}

/** Satu slot tayang mingguan — yang dirender kartu preview + halaman Jadwal. */
data class WeeklySlot(
    val slug: String?,
    val title: String,
    val poster: String,
    val episode: Int,
    val airTimeMs: Long,
    val dayLabel: String,
    /** Waktu tercatat (jam tayang terakhir) — untuk hitung slot minggu depan saat tick. */
    val storedTimeMs: Long,
    /** Episode tercatat — untuk hitung episode slot minggu depan. */
    val storedEpisode: Int
)

/**
 * Semua slot minggu ini dari respons `api/schedule` (7 hari):
 * tiap item → slot berikutnya (nextSlotMs) + nomor episode slot
 * (slotEpisodeNumber), lalu diurutkan jam tayang menaik (lintas hari).
 * Item tanpa `time` valid, tanpa episode yang bisa dibaca, atau tanpa
 * slot (basi/label asing) TIDAK MASUK — tidak ada episode palsu,
 * tidak ada kartu tanpa jam.
 */
fun weeklySlots(days: List<SankaScheduleDay>, nowMs: Long): List<WeeklySlot> {
    val slots = mutableListOf<WeeklySlot>()
    for (day in days) {
        // Label hilang/tidak dikenal → fallback ke hari dari `time`
        // tersimpan tiap item (SCH-58) — hari TIDAK di-skip di sini.
        val label = day.day?.trim()?.takeIf { it in SCHEDULE_WEEKDAYS }
        for (item in day.list.orEmpty()) {
            val storedMs = parseAirTimeMs(item.time) ?: continue
            val slotMs = nextSlotMs(storedMs, label, nowMs) ?: continue
            val storedEpisode = item.episode?.trim()?.toIntOrNull() ?: continue
            val effectiveLabel = label ?: dayLabelOf(storedMs)
            slots += WeeklySlot(
                slug = item.slug,
                title = item.title ?: "",
                poster = item.posterUrl,
                episode = slotEpisodeNumber(storedEpisode, storedMs, slotMs),
                airTimeMs = slotMs,
                dayLabel = effectiveLabel,
                storedTimeMs = storedMs,
                storedEpisode = storedEpisode
            )
        }
    }
    return slots.sortedBy { it.airTimeMs }
}

/**
 * Slot minggu depan dari satu slot yang baru tayang — dipakai tick
 * adapter: kartu lama hilang, slot minggu depannya langsung muncul
 * (countdown ~7 hari, episode +1). null = tidak ada slot minggu depan
 * (data terlalu tua — kartu dihapus, tidak diganti).
 */
fun nextWeekSlot(slot: WeeklySlot, nowMs: Long): WeeklySlot? {
    val nextMs = nextSlotMs(slot.storedTimeMs, slot.dayLabel, nowMs) ?: return null
    return slot.copy(
        episode = slotEpisodeNumber(slot.storedEpisode, slot.storedTimeMs, nextMs),
        airTimeMs = nextMs
    )
}

/**
 * Urutkan slot menurut jam tayang menaik. Urutan stabil untuk jam yang
 * sama (sortedBy Kotlin stabil).
 */
fun sortByAirTime(slots: List<WeeklySlot>): List<WeeklySlot> =
    slots.sortedBy { it.airTimeMs }

/**
 * `true` hanya bila jam tayang slot masih di depan
 * (`airTimeMs > nowMs`). Batas tegas: `airTimeMs == nowMs` → `false`
 * (tepat 0 = sudah tayang = hilang).
 */
fun isUpcoming(slot: WeeklySlot, nowMs: Long): Boolean = slot.airTimeMs > nowMs

/**
 * Pisahkan slot menjadi (segera rilis, kedaluwarsa). Pertama = slot
 * segera rilis, diurutkan jam tayang menaik. Kedua = slot kedaluwarsa
 * (`airTimeMs <= nowMs` — hanya terjadi bila `nowMs` maju melewati
 * slot yang dihitung sebelumnya; slot yang baru dihitung weeklySlots
 * SELALU di depan).
 *
 * Dipakai ticker untuk tahu apa yang harus dihapus; memanggilnya
 * lagi pada sisa list menghasilkan daftar kedaluwarsa KOSONG — inilah
 * yang menjamin refresh Beranda hanya sekali per judul.
 */
fun partitionUpcoming(
    slots: List<WeeklySlot>,
    nowMs: Long
): Pair<List<WeeklySlot>, List<WeeklySlot>> {
    val upcoming = mutableListOf<WeeklySlot>()
    val expired = mutableListOf<WeeklySlot>()
    for (slot in slots) {
        if (slot.airTimeMs > nowMs) upcoming.add(slot) else expired.add(slot)
    }
    return sortByAirTime(upcoming) to expired
}

/** Satu kelompok hari di halaman Jadwal. */
data class ScheduleDaySection(val day: String, val items: List<WeeklySlot>)

/**
 * Urutan hari halaman Jadwal mulai HARI INI (dinamis, v2.0.15 Revisi 3
 * — R3-1): putar `SCHEDULE_WEEKDAYS` mulai dari label hari WIB dari
 * `nowMs` (jam HP, zona Asia/Jakarta — sama seperti hitung mundur).
 * "Rabu → Selasa" HANYA contoh 02 Des 2026, BUKAN aturan: besok mulai
 * Kamis, lusa mulai Jumat, muter terus. TIDAK ADA nama hari yang
 * dipatok tetap — kecuali sebagai contoh bertanggal di komentar/uji.
 */
fun rotatedWeekdays(nowMs: Long): List<String> {
    val today = Instant.ofEpochMilli(nowMs).atZone(SCHEDULE_ZONE_ID).dayOfWeek
    val todayLabel = LABEL_BY_DAY_OF_WEEK[today] ?: "Senin"
    val start = SCHEDULE_WEEKDAYS.indexOf(todayLabel).coerceAtLeast(0)
    return SCHEDULE_WEEKDAYS.drop(start) + SCHEDULE_WEEKDAYS.take(start)
}

/**
 * Kelompok hari halaman Jadwal: urutan hari DIPUTAR mulai hari ini
 * (rotatedWeekdays — R3-1), bukan Senin tetap; hanya hari yang punya
 * ≥1 slot segera rilis yang menjadi section (hari kosong dihilangkan);
 * slot dalam section diurutkan jam tayang menaik.
 */
fun upcomingSections(
    days: List<SankaScheduleDay>,
    nowMs: Long
): List<ScheduleDaySection> = upcomingSectionsFromSlots(weeklySlots(days, nowMs), nowMs)

/**
 * Varian yang sama dari daftar slot yang sudah jadi (dipakai
 * JadwalActivity setelah penyaringan Ecchi/donghua — jangan hitung
 * slot dua kali).
 */
fun upcomingSectionsFromSlots(
    slots: List<WeeklySlot>,
    nowMs: Long
): List<ScheduleDaySection> {
    val (upcoming, _) = partitionUpcoming(slots, nowMs)
    return rotatedWeekdays(nowMs).mapNotNull { label ->
        val daySlots = upcoming.filter { it.dayLabel == label }
        if (daySlots.isEmpty()) null
        else ScheduleDaySection(label, daySlots)
    }
}

/**
 * Preview Beranda: terima daftar slot yang sudah disaring
 * Ecchi/donghua (pemanggil yang menggabungkan hari), saring
 * `isUpcoming`, urutkan jam tayang menaik secara global (lintas
 * hari), ambil 5 pertama.
 */
fun upcomingPreview(
    slots: List<WeeklySlot>,
    nowMs: Long
): List<WeeklySlot> {
    val (upcoming, _) = partitionUpcoming(slots, nowMs)
    return upcoming.take(5)
}

/**
 * Keputusan tampil preview Beranda — fungsi murni
 * (TANPA import Android): `slots == null` → NO_DATA (tidak ada data
 * sama sekali — fetch gagal DAN tanpa cache → section GONE); data ada
 * tapi 0 upcoming → EMPTY (section VISIBLE + teks kosong); ada
 * upcoming → WITH_ITEMS. TIDAK membedakan sumber data (jaringan vs
 * cache) — yang penting data ADA atau tidak. List kosong (bukan null)
 * berarti data ADA tapi isinya kosong → EMPTY, bukan NO_DATA.
 */
enum class SchedulePreviewState { WITH_ITEMS, EMPTY, NO_DATA }

fun previewState(
    slots: List<WeeklySlot>?,
    nowMs: Long
): SchedulePreviewState {
    if (slots == null) return SchedulePreviewState.NO_DATA
    return if (upcomingPreview(slots, nowMs).isEmpty()) {
        SchedulePreviewState.EMPTY
    } else {
        SchedulePreviewState.WITH_ITEMS
    }
}
