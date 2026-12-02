package animelovers.rebornhd.ui.adapter

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import animelovers.rebornhd.R
import animelovers.rebornhd.databinding.ItemScheduleHeadingBinding
import animelovers.rebornhd.databinding.ItemScheduleRowBinding
import animelovers.rebornhd.util.ScheduleDaySection
import animelovers.rebornhd.util.WeeklySlot
import animelovers.rebornhd.util.formatCountdown
import animelovers.rebornhd.util.nextWeekSlot
import animelovers.rebornhd.util.partitionUpcoming

/**
 * Baris halaman Jadwal (v2.0.14; v2.0.15: slot mingguan) — mengikuti
 * struktur item_browse_list.xml (poster 105×135 kiri; judul 18sp;
 * 2 baris 14sp: "Episode N", hitung mundur tebal biru).
 *
 * Revisi 1: daftar dikelompokkan per hari dengan HEADING HARI — 2 view
 * type (`TYPE_HEADING` + `TYPE_ROW`). Baris hari di bawah judul
 * DIHAPUS; hari hanya tampil sebagai heading kelompok. Daftar HANYA
 * berisi judul yang segera rilis. tick(nowMs) mengembalikan daftar
 * judul yang kedaluwarsa pada tick itu — baris yang kedaluwarsa
 * diganti slot minggu depannya di posisi yang sama; hanya yang tanpa
 * slot minggu depan yang dihapus (notifyItemRemoved; heading ikut
 * terhapus bila section-nya kosong). TIDAK ADA tanggal di baris ini.
 * tick hanya memperbarui TextView hitung mundur pada holder yang
 * sedang terikat (terlihat) — TANPA submitList/rebind per detik.
 */
class ScheduleRowAdapter(
    private val onClick: (WeeklySlot) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class DisplayItem {
        data class Heading(val day: String) : DisplayItem()
        data class Row(val item: WeeklySlot) : DisplayItem()
    }

    companion object {
        private const val TYPE_HEADING = 0
        private const val TYPE_ROW = 1
    }

    private var sections: List<ScheduleDaySection> = emptyList()
    private var display: List<DisplayItem> = emptyList()
    private var nowMs: Long = System.currentTimeMillis()
    private val boundHolders = mutableSetOf<RowHolder>()

    fun submitList(sections: List<ScheduleDaySection>) {
        this.sections = sections
        display = flatten(sections)
        nowMs = System.currentTimeMillis()
        notifyDataSetChanged()
    }

    /**
     * Perbarui teks hitung mundur holder terlihat saja (tiap 1 detik).
     * Mengembalikan daftar judul yang kedaluwarsa pada tick ini — baris
     * yang kedaluwarsa diganti slot minggu depannya (notifyItemChanged);
     * hanya yang tanpa slot minggu depan yang dihapus
     * (notifyItemRemoved, dari indeks tertinggi ke terendah agar posisi
     * tetap valid); heading yang section-nya kehilangan item terakhir
     * ikut terhapus di detik yang sama. Pemanggil (JadwalActivity)
     * memicu refresh Beranda sekali bila daftar ini tidak kosong.
     */
    fun tick(now: Long): List<WeeklySlot> {
        nowMs = now
        val expired = mutableListOf<WeeklySlot>()
        // Slot minggu depan untuk tiap baris kedaluwarsa — daftar
        // pasangan (bukan map: dua slot yang kebetulan sama persis
        // tidak boleh saling menimpa).
        val successors = mutableListOf<Pair<WeeklySlot, WeeklySlot>>()
        val newSections = mutableListOf<ScheduleDaySection>()
        for (section in sections) {
            val (_, sectionExpired) = partitionUpcoming(section.items, now)
            expired += sectionExpired
            val newItems = mutableListOf<WeeklySlot>()
            for (item in section.items) {
                if (sectionExpired.any { it === item }) {
                    val next = nextWeekSlot(item, now)
                    if (next != null) {
                        successors += item to next
                        newItems += next
                    }
                    // Tanpa slot minggu depan → baris dihapus.
                } else {
                    newItems += item
                }
            }
            if (newItems.isNotEmpty()) {
                newSections += ScheduleDaySection(section.day, newItems)
            }
        }
        if (expired.isEmpty()) {
            updateVisibleCountdowns()
            return emptyList()
        }
        // Posisi display lama yang hilang: baris kedaluwarsa tanpa
        // pengganti + heading yang section-nya kosong. Posisi yang
        // berubah: baris kedaluwarsa yang diganti slot minggu depannya.
        val aliveDays = newSections.map { it.day }.toSet()
        val removedPositions = mutableListOf<Int>()
        val changedPositions = mutableListOf<Int>()
        for (i in display.indices) {
            when (val d = display[i]) {
                is DisplayItem.Heading -> if (d.day !in aliveDays) removedPositions += i
                is DisplayItem.Row -> {
                    if (expired.any { it === d.item }) {
                        // Identitas objek (bukan equals) — supaya item
                        // kembar tidak ikut terganti/terhapus.
                        if (successors.any { it.first === d.item }) changedPositions += i
                        else removedPositions += i
                    }
                }
            }
        }
        sections = newSections
        display = flatten(newSections)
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
            if (display.none { it is DisplayItem.Row && it.item === item }) continue
            bindCountdown(holder.binding, item)
        }
    }

    private fun flatten(sections: List<ScheduleDaySection>): List<DisplayItem> {
        val out = mutableListOf<DisplayItem>()
        for (section in sections) {
            out += DisplayItem.Heading(section.day)
            for (item in section.items) out += DisplayItem.Row(item)
        }
        return out
    }

    inner class HeadingHolder(val binding: ItemScheduleHeadingBinding) :
        RecyclerView.ViewHolder(binding.root)

    inner class RowHolder(val binding: ItemScheduleRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        /** Item yang sedang terikat ke holder ini (untuk tick + klik). */
        var boundItem: WeeklySlot? = null

        init {
            binding.root.setOnClickListener {
                boundItem?.let { onClick(it) }
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (display[position]) {
        is DisplayItem.Heading -> TYPE_HEADING
        is DisplayItem.Row -> TYPE_ROW
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADING) {
            HeadingHolder(ItemScheduleHeadingBinding.inflate(inflater, parent, false))
        } else {
            RowHolder(ItemScheduleRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val d = display[position]) {
            is DisplayItem.Heading -> {
                (holder as HeadingHolder).binding.headingTextJadwal.text = d.day
            }
            is DisplayItem.Row -> {
                val h = holder as RowHolder
                val item = d.item
                val b = h.binding
                h.boundItem = item
                boundHolders.add(h)
                loadPoster(
                    b.posterViewJadwal, item.poster,
                    widthDp = 105, heightDp = 135, onPosterClick = { onClick(item) }
                )
                b.titleViewJadwal.text = item.title
                b.episodeTextJadwal.text = "Episode ${item.episode}"
                b.episodeTextJadwal.visibility = View.VISIBLE
                bindCountdown(b, item)
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is RowHolder) {
            holder.boundItem = null
            boundHolders.remove(holder)
        }
        super.onViewRecycled(holder)
    }

    private fun bindCountdown(b: ItemScheduleRowBinding, item: WeeklySlot) {
        val ctx = b.root.context
        val text = formatCountdown(item.airTimeMs - nowMs)
        if (text != null) {
            b.countdownTextJadwal.visibility = View.VISIBLE
            b.countdownTextJadwal.text = text
            b.countdownTextJadwal.setTypeface(null, Typeface.BOLD)
            b.countdownTextJadwal.setTextColor(
                ContextCompat.getColor(ctx, R.color.jadwal_countdown)
            )
        } else {
            // Kedaluwarsa (null) — tidak ada teks pengganti; baris
            // diganti slot minggu depannya oleh tick, jadi cabang ini
            // tidak mungkin tercapai dalam alur normal. Sembunyikan saja.
            b.countdownTextJadwal.visibility = View.GONE
        }
    }

    override fun getItemCount(): Int = display.size
}
