package animelovers.rebornhd.ui.adapter

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import animelovers.rebornhd.R
import animelovers.rebornhd.databinding.ItemSchedulePreviewBinding
import animelovers.rebornhd.util.WeeklySlot
import animelovers.rebornhd.util.formatCountdown
import animelovers.rebornhd.util.nextWeekSlot
import animelovers.rebornhd.util.partitionUpcoming

/**
 * Kartu preview "Jadwal Tayang" di Beranda (v2.0.14; v2.0.15: slot
 * mingguan) — SALINAN persis item_update.xml (poster 100×150, judul
 * nempel di bawah poster, badge "Ep N" kanan atas, badge status kiri
 * bawah) + SATU baris hitung mundur DI BAWAH kartu (11sp, tebal,
 * holo_blue_light).
 *
 * Badge status diisi dari item home yang slug-nya cocok (peta
 * slug → status dari HomeFragment); bila tidak ada yang cocok → badge
 * GONE (JANGAN hardcode "Ongoing").
 *
 * Revisi 1: preview HANYA berisi judul yang segera rilis. tick(nowMs)
 * mengembalikan daftar judul yang kedaluwarsa pada tick itu — kartu
 * yang mencapai 0 hilang di detik itu juga, dan slot minggu depannya
 * LANGSUNG muncul di posisi yang sama (countdown ~7 hari, episode +1);
 * hanya slot yang datanya terlalu tua (tanpa slot minggu depan) yang
 * benar-benar dihapus (notifyItemRemoved). Tidak pernah berbalik jadi
 * teks apa pun. tick hanya memperbarui TextView hitung mundur pada
 * holder yang sedang terikat (terlihat) — TANPA submitList/rebind
 * per detik.
 */
class SchedulePreviewAdapter(
    private val onClick: (WeeklySlot) -> Unit
) : RecyclerView.Adapter<SchedulePreviewAdapter.Holder>() {

    private var items: List<WeeklySlot> = emptyList()
    private var statusBySlug: Map<String, String?> = emptyMap()
    private var nowMs: Long = System.currentTimeMillis()
    private val boundHolders = mutableSetOf<Holder>()

    fun submitList(list: List<WeeklySlot>, statusBySlug: Map<String, String?>) {
        items = list
        this.statusBySlug = statusBySlug
        nowMs = System.currentTimeMillis()
        notifyDataSetChanged()
    }

    /**
     * Perbarui teks hitung mundur holder terlihat saja (tiap 1 detik).
     * Mengembalikan daftar judul yang kedaluwarsa pada tick ini — kartu
     * yang kedaluwarsa diganti slot minggu depannya di posisi yang sama
     * (notifyItemChanged); hanya yang tanpa slot minggu depan yang
     * dihapus (notifyItemRemoved, dari indeks tertinggi ke terendah
     * agar posisi tetap valid). Pemanggil (HomeFragment) memicu
     * refresh Beranda sekali bila daftar ini tidak kosong.
     */
    fun tick(now: Long): List<WeeklySlot> {
        nowMs = now
        val (_, expired) = partitionUpcoming(items, now)
        if (expired.isEmpty()) {
            updateVisibleCountdowns()
            return emptyList()
        }
        val newItems = mutableListOf<WeeklySlot>()
        val removedPositions = mutableListOf<Int>()
        val changedPositions = mutableListOf<Int>()
        for ((index, item) in items.withIndex()) {
            // Identitas objek — bukan equals — supaya item kembar tidak
            // ikut terganti/terhapus.
            if (expired.any { it === item }) {
                val next = nextWeekSlot(item, now)
                if (next != null) {
                    newItems += next
                    changedPositions += index
                } else {
                    removedPositions += index
                }
            } else {
                newItems += item
            }
        }
        items = newItems
        for (pos in removedPositions.sortedDescending()) notifyItemRemoved(pos)
        for (pos in changedPositions) {
            // Posisi berubah bergeser sejumlah yang dihapus sebelumnya.
            notifyItemChanged(pos - removedPositions.count { it < pos })
        }
        updateVisibleCountdowns()
        return expired
    }

    /** Perbarui teks hitung mundur holder terlihat saja. */
    private fun updateVisibleCountdowns() {
        for (holder in boundHolders.toList()) {
            // Pakai item yang terikat ke holder (bukan posisi) — posisi
            // bisa basi tepat setelah notifyItemRemoved.
            val item = holder.boundItem ?: continue
            if (items.none { it === item }) continue
            bindCountdown(holder.binding, item)
        }
    }

    inner class Holder(val binding: ItemSchedulePreviewBinding) :
        RecyclerView.ViewHolder(binding.root) {
        /** Item yang sedang terikat ke holder ini (untuk tick + klik). */
        var boundItem: WeeklySlot? = null

        init {
            binding.root.setOnClickListener {
                boundItem?.let { onClick(it) }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemSchedulePreviewBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val b = holder.binding
        holder.boundItem = item
        boundHolders.add(holder)
        loadPoster(b.posterView, item.poster, onPosterClick = { onClick(item) })
        b.titleView.text = item.title
        val status = item.slug?.let { statusBySlug[it] }
        b.statusTextUpdate.text = status ?: ""
        b.statusTextUpdate.visibility =
            if (status.isNullOrBlank()) View.GONE else View.VISIBLE
        b.episodeUpdate.text = "Ep ${item.episode}"
        b.episodeUpdate.visibility = View.VISIBLE
        bindCountdown(b, item)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.boundItem = null
        boundHolders.remove(holder)
        super.onViewRecycled(holder)
    }

    private fun bindCountdown(b: ItemSchedulePreviewBinding, item: WeeklySlot) {
        val ctx = b.root.context
        val text = formatCountdown(item.airTimeMs - nowMs)
        if (text != null) {
            b.countdownText.visibility = View.VISIBLE
            b.countdownText.text = text
            b.countdownText.setTypeface(null, Typeface.BOLD)
            b.countdownText.setTextColor(
                ContextCompat.getColor(ctx, R.color.jadwal_countdown)
            )
        } else {
            // Kedaluwarsa (null) — tidak ada teks pengganti; kartu
            // diganti slot minggu depannya oleh tick, jadi cabang ini
            // tidak mungkin tercapai dalam alur normal. Sembunyikan saja.
            b.countdownText.visibility = View.GONE
        }
    }

    override fun getItemCount(): Int = items.size
}
