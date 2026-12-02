package animelovers.rebornhd.ui.schedule

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import animelovers.rebornhd.R
import animelovers.rebornhd.app
import animelovers.rebornhd.data.api.RateLimitException
import animelovers.rebornhd.databinding.ActivityJadwalBinding
import animelovers.rebornhd.ui.BaseActivity
import animelovers.rebornhd.ui.adapter.ScheduleRowAdapter
import animelovers.rebornhd.ui.detail.DetailActivity
import animelovers.rebornhd.ui.main.MainActivity
import animelovers.rebornhd.util.DiagError
import animelovers.rebornhd.util.DiagLog
import animelovers.rebornhd.util.KillSwitch
import animelovers.rebornhd.util.setTintedNavigationIcon
import animelovers.rebornhd.util.upcomingSectionsFromSlots
import animelovers.rebornhd.util.weeklySlots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Halaman "Jadwal Tayang" penuh (v2.0.14) — dibuka dari "Lainnya"
 * section Jadwal di Beranda. Ikuti pola LainnyaActivity
 * (BaseActivity + start(context) + toolbar + SwipeRefreshLayout).
 *
 * TANPA tab hari: daftar vertikal dikelompokkan per hari dengan
 * HEADING HARI (urutan hari DIPUTAR mulai HARI INI, dinamis — R3-1;
 * hari kosong tidak tampil); dalam satu hari urut jam tayang menaik. Hanya judul yang SEGERA rilis yang
 * tampil — judul yang countdown-nya mencapai 0 langsung hilang dari
 * daftar (dan memicu refresh Beranda sekali, lihat
 * refreshHomeAfterExpiry). Tiap baris: poster kiri, judul,
 * "Episode N", hitung mundur biru berdetak tiap detik. TIDAK ADA
 * baris hari di bawah judul, TIDAK ADA tulisan kedaluwarsa.
 */
class JadwalActivity : BaseActivity() {

    private lateinit var binding: ActivityJadwalBinding
    private lateinit var adapter: ScheduleRowAdapter

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, JadwalActivity::class.java)
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJadwalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarJadwal.title = getString(R.string.jadwal_tayang)
        binding.toolbarJadwal.setTintedNavigationIcon(R.drawable.ic_arrow_back_black_24dp)
        binding.toolbarJadwal.setNavigationOnClickListener { finish() }

        adapter = ScheduleRowAdapter { item ->
            val slug = item.slug ?: return@ScheduleRowAdapter
            DetailActivity.start(this, slug, item.title, item.poster)
        }
        binding.recyclerViewJadwalList.apply {
            layoutManager = LinearLayoutManager(this@JadwalActivity)
            adapter = this@JadwalActivity.adapter
        }

        binding.swipeContainerJadwal.setOnRefreshListener { load() }

        // Ticker hitung mundur (pola HomeFragment): tiap 1 detik,
        // hanya holder terlihat yang diperbarui; berhenti saat
        // activity tidak terlihat. Revisi 1: tick mengembalikan judul
        // yang kedaluwarsa pada tick itu (dan sudah menghapusnya dari
        // daftar, heading kosong ikut terhapus) — bila ada, refresh
        // Beranda sekali agar Episode Baru segera memuat episode yang
        // baru tayang itu.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1_000L)
                    val expired = adapter.tick(System.currentTimeMillis())
                    if (expired.isNotEmpty()) refreshHomeAfterExpiry()
                }
            }
        }

        load()
    }

    override fun onResume() {
        super.onResume()
        // Gerbang saklar (pola MainActivity): bila MATI saat kembali
        // ke layar ini, tampilkan error state Beranda yang sama
        // ("Server Animekompi Putus"), bukan layar mati baru.
        if (KillSwitch.isDead()) {
            MainActivity.startDead(this)
            finish()
        }
    }

    private fun load() {
        lifecycleScope.launch {
            // v2.0.11 (delta F-3): gerbang MATI — jangan minta /home.
            // Jalur pemulihan proses: bila proses ini belum pernah cek,
            // paksa satu kali cek dulu (F-1), lalu putuskan.
            KillSwitch.ensureCheckedInProcess(app())
            if (KillSwitch.isDead()) {
                MainActivity.startDead(this@JadwalActivity)
                finish()
                return@launch
            }
            try {
                val repo = app().sankaRepository
                // v2.0.13 (fail-safe): akses auth yang melempar → anggap
                // tamu (judul Ecchi disaring), BUKAN crash.
                val unlocked = runCatching { app().authRepository.isSignedIn() }
                    .onFailure { e ->
                        app().diagLogger.warn(
                            DiagLog.TAG_APP,
                            "init auth gagal (${DiagError.describe(e)}) — dianggap tamu",
                        )
                    }
                    .getOrDefault(false) && prefs.ecchiEnabled == "1"
                val home = repo.home()
                // Cache memori dulu (dalam TTL tanpa jaringan baru);
                // kosong → schedule() (jalur cache yang sama).
                val days = repo.scheduleCached() ?: repo.schedule()
                // v2.0.15: hitung slot minggu ini SEKALI (weeklySlots),
                // saring Ecchi/donghua (fungsi murni yang sama dengan
                // preview Beranda — jangan ada dua logika saring),
                // lalu kelompokkan per hari (upcomingSections dari slot
                // yang sudah disaring — jangan hitung slot dua kali).
                val nowMs = System.currentTimeMillis()
                val slots = weeklySlots(days, nowMs)
                val visible = repo.visibleScheduleItems(slots, home, unlocked)
                // Revisi 1 (v2.0.15: slot mingguan): hanya judul SEGERA
                // rilis, dikelompokkan per hari dengan heading (urutan
                // hari diputar mulai hari ini, dinamis — R3-1; hari
                // kosong tidak tampil); item tanpa slot (tanpa `time`
                // valid / tanpa episode / data terlalu tua) tidak tampil.
                val sections = upcomingSectionsFromSlots(visible, nowMs)
                adapter.submitList(sections)
                binding.emptyTextJadwal.visibility =
                    if (sections.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: RateLimitException) {
                // 429 → empty-state + WARN, TANPA toast (PRD item 3).
                app().diagLogger.warn(DiagLog.TAG_HOME, "Jadwal gagal (429)")
                showEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app().diagLogger.warn(
                    DiagLog.TAG_HOME,
                    "Jadwal gagal (${DiagError.describe(e)})"
                )
                showEmpty()
            } finally {
                binding.swipeContainerJadwal.isRefreshing = false
            }
        }
    }

    /**
     * v2.0.14 Revisi 1: saat ada judul jadwal yang baru tayang, refresh
     * data Beranda SEKALI (batch per tick) agar Episode Baru segera
     * memuat episode itu, begitu Sanka mencantumkannya di latestupdate.
     * Memakai homeFresh() + callWithRetry yang sudah ada: 429 → diam +
     * WARN, tanpa retry, tanpa toast. Di activity ini tidak ada render
     * ulang selain penghapusan judul dari list (sudah dilakukan tick);
     * Beranda yang segar dibaca HomeFragment.onResume saat pengguna
     * kembali. Non-goal: bila Sanka belum mencantumkan episode itu,
     * Episode Baru belum menampilkannya — batas data server.
     */
    private fun refreshHomeAfterExpiry() {
        lifecycleScope.launch {
            val repo = app().sankaRepository
            try {
                repo.homeFresh()
            } catch (e: RateLimitException) {
                app().diagLogger.warn(
                    DiagLog.TAG_HOME,
                    "Jadwal kedaluwarsa — refresh Beranda gagal (429)"
                )
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app().diagLogger.warn(
                    DiagLog.TAG_HOME,
                    "Jadwal kedaluwarsa — refresh Beranda gagal (${DiagError.describe(e)})"
                )
            }
        }
    }

    private fun showEmpty() {
        adapter.submitList(emptyList())
        binding.emptyTextJadwal.visibility = View.VISIBLE
    }
}
