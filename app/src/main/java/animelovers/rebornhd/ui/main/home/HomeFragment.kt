package animelovers.rebornhd.ui.main.home

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import animelovers.rebornhd.R
import animelovers.rebornhd.app
import animelovers.rebornhd.data.api.RateLimitException
import animelovers.rebornhd.data.model.SankaAnime
import animelovers.rebornhd.data.model.SankaEpisodeItem
import animelovers.rebornhd.data.model.SankaHome
import animelovers.rebornhd.data.model.SankaScheduleDay
import animelovers.rebornhd.databinding.FragmentHomeBinding
import animelovers.rebornhd.ui.adapter.MostViewAdapter
import animelovers.rebornhd.ui.adapter.SchedulePreviewAdapter
import animelovers.rebornhd.ui.adapter.SlideAdapter
import animelovers.rebornhd.ui.adapter.UpdateAdapter
import animelovers.rebornhd.ui.detail.DetailActivity
import animelovers.rebornhd.ui.episode.LainnyaActivity
import animelovers.rebornhd.ui.main.MainActivity
import animelovers.rebornhd.ui.schedule.JadwalActivity
import animelovers.rebornhd.util.Constants
import animelovers.rebornhd.util.DiagError
import animelovers.rebornhd.util.DiagLog
import animelovers.rebornhd.util.KillEvaluation
import animelovers.rebornhd.util.KillSwitch
import animelovers.rebornhd.util.SchedulePreviewState
import animelovers.rebornhd.util.isOnline
import animelovers.rebornhd.util.previewState
import animelovers.rebornhd.util.toast
import animelovers.rebornhd.util.toastSankaError
import animelovers.rebornhd.util.upcomingPreview
import animelovers.rebornhd.util.weeklySlots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Beranda — adaptasi fragment_home asli.
 * Slider (auto-scroll 3 detik) + Episode Baru (horizontal, 9 item + Lainnya)
 * + Terlaris (horizontal, 10 teratas). Info DIHAPUS di v2 (desain.md §14).
 *
 * Sumber (Sanka, satu request /home):
 * - Slider = home.featured (5 pertama).
 * - Episode Baru = home.latestEpisodes (item EPISODE: judul "… Episode N",
 *   ketuk → Detail anime-nya; disaring Ecchi dengan mencocokkan animeSlug
 *   ke daftar ber-genre di respons home yang sama — anime yang tidak ada
 *   di daftar itu tetap tampil, playback-nya tetap dikunci Detail).
 * - Terlaris = home.popular (popularWeekly, lalu popularAllTime) —
 *   badge jumlah tonton hanya bila Sanka menyediakannya (views > 0).
 */
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private lateinit var slideAdapter: SlideAdapter
    private lateinit var updateAdapter: UpdateAdapter
    private lateinit var mostViewAdapter: MostViewAdapter
    private lateinit var schedulePreviewAdapter: SchedulePreviewAdapter

    private var home: SankaHome? = null
    // v2.0.14: data jadwal mentah (7 hari) untuk preview Beranda —
    // diisi loadScheduleSuspend(), dipakai ulang applySchedule()
    // saat gerbang Ecchi berubah (onResume → applyData).
    private var scheduleDays: List<SankaScheduleDay>? = null
    private var lastEcchiUnlocked: Boolean? = null
    // v2.0.11: penanda muat pertama Beranda — supaya kolektor state
    // saklar tidak memuat dua kali (onViewCreated sudah memuat saat
    // IZINKAN) tapi tetap memuat bila aplikasi dibuka saat MATI lalu
    // saklar kembali IZINKAN.
    private var initialLoadDone = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        slideAdapter = SlideAdapter { openDetail(it) }
        binding.simpleAdapterViewFlipper.adapter = slideAdapter
        binding.simpleAdapterViewFlipper.isUserInputEnabled = true

        updateAdapter = UpdateAdapter { openDetailFromEpisode(it) }
        binding.recyclerViewUpdate.apply {
            // Horizontal (desain.md §4.1) — seperti aslinya.
            layoutManager = LinearLayoutManager(
                requireContext(), LinearLayoutManager.HORIZONTAL, false
            )
            adapter = updateAdapter
            // v2.0.10 #4: nested scrolling MATI di kedua baris — v2.0.9
            // item 9 sudah mematikan geser tab di tingkat ViewPager2
            // (isUserInputEnabled = false), jadi alasan v2.0.7 #9
            // (mencegah ViewPager2 mencegat gestur) sudah usang. Yang
            // tersisa dari `true` justru biang patah-patah: RecyclerView
            // horizontal di dalam ScrollView vertikal + SwipeRefreshLayout
            // — fling horizontal yang sedikit miring dipotong di tengah
            // jalan. Dengan `false`, baris memegang sendiri fling
            // horizontalnya; gulir vertikal halaman tetap via ScrollView.
            isNestedScrollingEnabled = false
        }

        mostViewAdapter = MostViewAdapter { openDetail(it) }
        binding.recyclerViewMostview.apply {
            layoutManager = LinearLayoutManager(
                requireContext(), LinearLayoutManager.HORIZONTAL, false
            )
            adapter = mostViewAdapter
            // v2.0.10 #4: sama seperti recyclerViewUpdate di atas.
            isNestedScrollingEnabled = false
        }

        // v2.0.14: baris preview "Jadwal Tayang" (kartu IDENTIK dengan
        // Episode Baru + hitung mundur di bawah kartu).
        schedulePreviewAdapter = SchedulePreviewAdapter { item ->
            val slug = item.slug ?: return@SchedulePreviewAdapter
            DetailActivity.start(
                requireContext(), slug, item.title, item.poster
            )
        }
        binding.recyclerViewJadwal.apply {
            layoutManager = LinearLayoutManager(
                requireContext(), LinearLayoutManager.HORIZONTAL, false
            )
            adapter = schedulePreviewAdapter
            // v2.0.10 #4: sama seperti kedua baris Beranda.
            isNestedScrollingEnabled = false
        }

        binding.lainnyajadwal.setOnClickListener {
            JadwalActivity.start(requireContext())
        }

        binding.lainnyaupdate.setOnClickListener {
            LainnyaActivity.start(requireContext(), LainnyaActivity.MODE_UPDATE)
        }
        binding.lainnyamostview.setOnClickListener {
            LainnyaActivity.start(requireContext(), LainnyaActivity.MODE_MOSTVIEW)
        }

        binding.swipeContainerHome.setOnRefreshListener { load() }

        // Auto-scroll slider tiap 3 detik selama fragment terlihat.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(Constants.SLIDER_INTERVAL_MS)
                    val count = slideAdapter.itemCount
                    if (count > 1) {
                        val next = (binding.simpleAdapterViewFlipper.currentItem + 1) % count
                        binding.simpleAdapterViewFlipper.setCurrentItem(next, true)
                    }
                }
            }
        }

        // v2.0.14: hitung mundur preview jadwal tiap 1 detik selama
        // fragment terlihat — hanya holder terlihat yang diperbarui
        // (adapter.tick), tanpa rebind per detik; berhenti saat
        // fragment tidak terlihat (tidak menguras baterai di latar).
        // Revisi 1: tick mengembalikan judul yang kedaluwarsa pada
        // tick itu (dan sudah menghapusnya dari preview) — bila ada,
        // refresh Beranda sekali agar Episode Baru segera memuat
        // episode yang baru tayang itu.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1_000L)
                    val expired = schedulePreviewAdapter.tick(System.currentTimeMillis())
                    if (expired.isNotEmpty()) {
                        refreshHomeAfterExpiry()
                        // Revisi 2 (i): bila kartu TERAKHIR di preview
                        // baru saja kedaluwarsa → alih ke teks kosong
                        // di detik itu juga; section tetap VISIBLE,
                        // tidak hilang.
                        if (schedulePreviewAdapter.itemCount == 0) {
                            _binding?.let { b ->
                                b.layoutJadwal.visibility = View.VISIBLE
                                b.recyclerViewJadwal.visibility = View.GONE
                                b.jadwalEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }

        // v2.0.11: tombol "Coba Lagi" di error state server.
        binding.serverError.serverErrorRetry.setOnClickListener { retryKillCheck() }

        // v2.0.11: terapkan evaluasi saklar terbaru — MATI → error state
        // server menutupi Beranda; IZINKAN → sembunyikan + muat bila
        // Beranda belum pernah dimuat (mis. aplikasi dibuka saat MATI).
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                KillSwitch.state.collect { decision -> applyKillState(decision) }
            }
        }

        if (KillSwitch.isDead()) {
            applyKillState(KillSwitch.current())
        } else {
            initialLoadDone = true
            load()
        }
    }

    override fun onResume() {
        super.onResume()
        // Bila gerbang Ecchi berubah (pulang dari Pengaturan), saring ulang.
        val unlocked = (activity as? MainActivity)?.isEcchiUnlocked()
        var needRender = false
        if (unlocked != null && lastEcchiUnlocked != null && unlocked != lastEcchiUnlocked) {
            needRender = true
        }
        // v2.0.14 Revisi 1: Beranda mungkin disegarkan saat pengguna
        // sedang di halaman Jadwal (judul kedaluwarsa → homeFresh di
        // JadwalActivity) — baca cache segar saat kembali ke Beranda,
        // agar episode yang baru tayang langsung terlihat di Episode
        // Baru tanpa perlu pull-to-refresh.
        val cachedHome = requireContext().app().sankaRepository.homeCached()
        if (cachedHome != null && cachedHome !== home) {
            home = cachedHome
            needRender = true
        }
        if (needRender) applyData()
        lastEcchiUnlocked = unlocked
    }

    /**
     * v2.0.14 Revisi 1: saat ada judul jadwal yang baru tayang, refresh
     * data Beranda SEKALI (batch per tick — bukan per judul, tidak
     * pernah tiap detik) agar Episode Baru segera memuat episode itu,
     * begitu Sanka mencantumkannya di latestupdate. Memakai homeFresh()
     * + callWithRetry yang sudah ada: 429 → diam + WARN, tanpa retry,
     * tanpa toast, tanpa loading spinner. Non-goal: bila Sanka belum
     * mencantumkan episode itu, Episode Baru belum menampilkannya —
     * itu batas data server, bukan bug aplikasi.
     */
    private fun refreshHomeAfterExpiry() {
        viewLifecycleOwner.lifecycleScope.launch {
            val repo = requireContext().app().sankaRepository
            val diagLogger = requireContext().app().diagLogger
            try {
                repo.homeFresh()
            } catch (e: RateLimitException) {
                diagLogger.warn(
                    DiagLog.TAG_HOME,
                    "Jadwal kedaluwarsa — refresh Beranda gagal (429)"
                )
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagLogger.warn(
                    DiagLog.TAG_HOME,
                    "Jadwal kedaluwarsa — refresh Beranda gagal (${DiagError.describe(e)})"
                )
                return@launch
            }
            if (!isAdded) return@launch
            // Render ulang dari cache repo TANPA load() ulang (jangan
            // memicu toast/loading): home segar + jadwal segar.
            home = repo.homeCached() ?: home
            repo.scheduleCached()?.let { renderSchedule(it) }
            applyData()
        }
    }

    private fun openDetail(anime: SankaAnime) {
        val slug = anime.slug ?: return
        DetailActivity.start(requireContext(), slug, anime.displayTitle, anime.posterUrl)
    }

    private fun openDetailFromEpisode(item: SankaEpisodeItem) {
        val slug = item.animeSlug ?: return
        DetailActivity.start(
            requireContext(),
            slug,
            item.animeTitle ?: item.title ?: "",
            item.posterUrl
        )
    }

    private fun load() {
        // v2.0.11: saat saklar MATI, jangan minta /home — error state
        // server yang tampil (bukan toast + Beranda kosong).
        if (KillSwitch.isDead()) {
            applyKillState(KillSwitch.current())
            return
        }
        // v2.0.6 #7: render dari CACHE dulu (bila ada, <10 menit) — Beranda
        // terisi instan di bukaan kedua; fetch segar tetap jalan di
        // belakang dan memperbarui tampilan bila selesai.
        // v2.0.7 #3: cache kini DUA lapis — memori (sinkron, di bawah)
        // + DISK (bila memori kosong: baca + parse JSON di IO, tanpa
        // jaringan — bukaan dingin setelah proses mati pun terisi instan;
        // fetch segar tetap jalan di belakang via homeFresh()).
        // Bila OFFLINE tapi cache ada → tampilkan cache tanpa toast (data
        // paling lama 10 menit — cukup segar); offline TANPA cache → toast
        // seperti dulu. Satu-satunya request di sini tetap repo.home() /
        // repo.homeFresh() (cache + dedup Mutex per kunci) — tidak ada
        // request tambahan, throttle 1,4 dtk tidak tersentuh.
        val repo = requireContext().app().sankaRepository
        val diagLogger = requireContext().app().diagLogger
        val start = SystemClock.elapsedRealtime()
        val memHome = repo.homeCached()
        if (memHome != null) {
            home = memHome
            applyData()
            diagLogger.info(
                DiagLog.TAG_HOME,
                "Beranda memori (${SystemClock.elapsedRealtime() - start}ms)"
            )
        }
        viewLifecycleOwner.lifecycleScope.launch {
            // Bukaan dingin (memori kosong): coba DISK dulu sebelum jaringan.
            if (home == null) {
                val diskHome = repo.homeDiskCached()
                if (diskHome != null) {
                    home = diskHome
                    applyData()
                    diagLogger.info(
                        DiagLog.TAG_HOME,
                        "Beranda disk (${SystemClock.elapsedRealtime() - start}ms)"
                    )
                }
            }
            if (!isAdded) return@launch
            if (!requireContext().isOnline()) {
                _binding?.swipeContainerHome?.isRefreshing = false
                // v2.0.14: offline — jadwal dari cache memori bila ada,
                // tanpa toast tambahan; tanpa cache → section tetap GONE.
                renderScheduleFromCache()
                if (home == null) {
                    requireContext().toast(getString(R.string.tidak_ada_koneksi))
                }
                return@launch
            }
            // Nyalakan spinner di awal — sebelumnya spinner hanya muncul saat
            // pull-to-refresh, jadi kegagalan instan terlihat tanpa tanda loading.
            binding.swipeContainerHome.isRefreshing = true
            // v2.0.14 item 4: bila fetch home melempar (apa pun,
            // termasuk 429) → jadwal TIDAK di-fetch.
            var homeFetchFailed = false
            try {
                // Bila tampilan berasal dari memori yang masih segar,
                // home() cukup (tanpa jaringan — datanya memang segar).
                // Bila dari disk / belum ada, homeFresh() memaksa fetch
                // jaringan — home() biasa akan mengembalikan data disk
                // (tanpa jaringan) dan tampilan tidak pernah diperbarui.
                home = if (memHome != null) repo.home() else repo.homeFresh()
                // v2.0.9 item 5: "jaringan" HANYA bila fetch jaringan
                // benar-benar jalan (memHome == null → homeFresh()).
                // Bila memHome != null, repo.home() di atas hanya baca
                // cache memori — tidak ada baris "jaringan" di sini
                // (baris "memori" sudah dicatat di atas).
                val ms = SystemClock.elapsedRealtime() - start
                if (memHome == null) {
                    diagLogger.info(DiagLog.TAG_HOME, "Beranda jaringan (${ms}ms)")
                    if (ms > DiagLog.SLOW_HOME_MS) {
                        diagLogger.warn(DiagLog.TAG_HOME, "Beranda lambat (${ms}ms)")
                    }
                }
                applyData()
            } catch (e: RateLimitException) {
                // Pesan rate limit persis (desain.md §14.3) — jangan
                // disamarkan jadi "Gagal memuat".
                homeFetchFailed = true
                diagLogger.error(DiagLog.TAG_HOME, "Beranda 429")
                requireContext().toast(getString(R.string.terlalu_banyak_permintaan))
            } catch (e: CancellationException) {
                // Pembatalan (layar ditinggalkan) harus lolos — jangan
                // ditelan jadi toast "Gagal memuat".
                throw e
            } catch (e: Exception) {
                // v2.0.10 item 2: tanpa simpleName (nama kelas 1 huruf R8).
                homeFetchFailed = true
                diagLogger.error(
                    DiagLog.TAG_HOME,
                    "Beranda gagal (${DiagError.describe(e)})"
                )
                requireContext().toastSankaError(e)
            } finally {
                if (isAdded) {
                    _binding?.swipeContainerHome?.isRefreshing = false
                }
            }
            // v2.0.14 item 4: jadwal SEQUENTIAL setelah home, di
            // coroutine yang sama — tanpa fan-out paralel. Bila fetch
            // home melempar → jadwal TIDAK di-fetch (jangan bakar
            // request kedua saat yang pertama sudah ditolak).
            if (!homeFetchFailed && home != null && isAdded && !KillSwitch.isDead()) {
                loadScheduleSuspend()
            }
        }
    }

    /**
     * v2.0.11: terapkan evaluasi saklar ke tampilan Beranda.
     * MATI → error state server menutupi Beranda (judul "Server Sanka
     * Putus", detail = kill_message). IZINKAN → sembunyikan; bila
     * Beranda belum pernah dimuat (dibuka saat MATI), muat sekarang.
     */
    private fun applyKillState(decision: KillEvaluation) {
        if (_binding == null) return
        if (!decision.allowed) {
            binding.serverError.serverErrorDetail.text = decision.message
            binding.serverError.root.visibility = View.VISIBLE
        } else {
            binding.serverError.root.visibility = View.GONE
            if (!initialLoadDone) {
                initialLoadDone = true
                load()
            }
        }
    }

    /**
     * v2.0.11: tombol "Coba Lagi" — cek ulang saklar. Hasil diterapkan
     * lewat kolektor state (applyKillState); selama MATI, error state
     * tetap tampil. Delta F-2: retry manual memaksa fetch segar
     * (force = true) — bukan cache interval 15 menit.
     */
    private fun retryKillCheck() {
        viewLifecycleOwner.lifecycleScope.launch {
            val b = _binding ?: return@launch
            b.serverError.serverErrorProgress.visibility = View.VISIBLE
            b.serverError.serverErrorRetry.isEnabled = false
            KillSwitch.check(requireContext().app(), force = true)
            if (!isAdded) return@launch
            _binding?.serverError?.serverErrorProgress?.visibility = View.GONE
            _binding?.serverError?.serverErrorRetry?.isEnabled = true
        }
    }

    private fun applyData() {
        val data = home ?: return
        val repo = requireContext().app().sankaRepository
        val unlocked = (activity as? MainActivity)?.isEcchiUnlocked() ?: false
        lastEcchiUnlocked = unlocked
        val featured = repo.visibleAnimes(data.featured.orEmpty(), unlocked)
        slideAdapter.submitList(featured.take(5))
        val latest = repo.visibleEpisodes(data.latestEpisodes.orEmpty(), data, unlocked)
        updateAdapter.submitList(latest.take(9))
        val popular = repo.visibleAnimes(data.popular, unlocked)
        mostViewAdapter.submitList(popular.take(10))
        // v2.0.14: saring ulang preview jadwal bila gerbang Ecchi
        // berubah (pulang dari Pengaturan).
        applySchedule()
    }

    /**
     * v2.0.14: render preview jadwal dari cache memori (jalur offline)
     * — tanpa jaringan, tanpa toast; tanpa cache → section tetap GONE.
     */
    private fun renderScheduleFromCache() {
        val cached = requireContext().app().sankaRepository.scheduleCached() ?: return
        renderSchedule(cached)
    }

    /**
     * v2.0.14 item 4: muat jadwal SEQUENTIAL setelah home, di coroutine
     * yang sama. Cache memori dulu (tanpa jaringan bila segar); kosong
     * → schedule() (jalur cache yang sama). Fetch dibungkus try/catch
     * SENDIRI (terpisah dari catch home): 429 → section GONE tanpa
     * toast; Exception lain → GONE + satu WARN; CancellationException
     * → dilempar ulang (jangan ditelan).
     */
    private suspend fun loadScheduleSuspend() {
        val repo = requireContext().app().sankaRepository
        val diagLogger = requireContext().app().diagLogger
        val cached = repo.scheduleCached()
        if (cached != null) {
            renderSchedule(cached)
            return
        }
        try {
            val days = repo.schedule()
            if (!isAdded) return
            renderSchedule(days)
        } catch (e: RateLimitException) {
            // 429 jadwal → section hilang diam-diam (Home sudah memberi
            // toast 429-nya sendiri bila home juga gagal; bila hanya
            // jadwal yang kena 429, diam saja — section hilang tanpa suara).
            diagLogger.warn(DiagLog.TAG_HOME, "Jadwal gagal (429) — section disembunyikan")
            hideScheduleSection()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagLogger.warn(
                DiagLog.TAG_HOME,
                "Jadwal gagal (${DiagError.describe(e)})"
            )
            hideScheduleSection()
        }
    }

    private fun renderSchedule(days: List<SankaScheduleDay>) {
        scheduleDays = days
        applySchedule()
    }

    /**
     * v2.0.14 item 2 (Revisi 2; v2.0.15: slot mingguan) — isi preview:
     * hitung slot minggu ini dari semua hari (weeklySlots) → saring
     * (visibleScheduleItems, fungsi murni yang sama dengan halaman
     * Jadwal) → keputusan tampil lewat fungsi murni previewState:
     * NO_DATA (tidak ada data) → section GONE (hideScheduleSection);
     * EMPTY (data ada, 0 judul segera rilis) → section VISIBLE + teks
     * kosong "Tidak ada anime yang rilis." (RecyclerView GONE);
     * WITH_ITEMS → 5 judul SEGERA rilis berikutnya lintas hari
     * (upcomingPreview: saring jam tayang masih di depan, urut jam
     * tayang menaik global, ambil 5 pertama). Kurang dari 5 →
     * tampilkan yang ada.
     */
    private fun applySchedule() {
        val b = _binding ?: return
        val days = scheduleDays ?: return
        val data = home ?: return
        val repo = requireContext().app().sankaRepository
        val unlocked = (activity as? MainActivity)?.isEcchiUnlocked() ?: false
        val nowMs = System.currentTimeMillis()
        val slots = weeklySlots(days, nowMs)
        val visible = repo.visibleScheduleItems(slots, data, unlocked)
        when (previewState(visible, nowMs)) {
            SchedulePreviewState.NO_DATA -> {
                hideScheduleSection()
            }
            SchedulePreviewState.EMPTY -> {
                b.layoutJadwal.visibility = View.VISIBLE
                b.recyclerViewJadwal.visibility = View.GONE
                b.jadwalEmpty.visibility = View.VISIBLE
            }
            SchedulePreviewState.WITH_ITEMS -> {
                val preview = upcomingPreview(visible, nowMs)
                schedulePreviewAdapter.submitList(preview, repo.homeStatusBySlug(data))
                b.layoutJadwal.visibility = View.VISIBLE
                b.recyclerViewJadwal.visibility = View.VISIBLE
                b.jadwalEmpty.visibility = View.GONE
            }
        }
    }

    private fun hideScheduleSection() {
        scheduleDays = null
        _binding?.layoutJadwal?.visibility = View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
