package animelovers.rebornhd.ui.episode

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.view.View
import androidx.appcompat.app.AlertDialog
import animelovers.rebornhd.R
import animelovers.rebornhd.databinding.DialogEpisodeModeBinding
import animelovers.rebornhd.util.isOnWifi
import animelovers.rebornhd.util.toast

/**
 * Dialog "Silahkan pilih salah satu mode" (v2.0.15 Revisi 3 — R3-3):
 * kembali seperti AnimeLovers asli / build pertama. Dialog mode v2.0.5
 * (D1) dihapus — ketuk episode langsung play; kini dialog dibuka lagi:
 * ketuk episode → dialog dulu (Streaming / Download / Batal).
 *
 * - Streaming → pemanggil membuka player seperti biasa (tidak ada
 *   perubahan alur putar).
 * - Download → antre DownloadManager ke Downloads/AnimLovers/
 *   <Judul>-Ep-<n>.mp4 (alur D1 yang sama seperti tombol unduh di
 *   player — VideoPlayActivity.downloadSource; duplikasi sengaja karena
 *   VideoPlayActivity beku dan tidak boleh disentuh di versi ini).
 *   Tombol HANYA tampil bila downloadUrl != null; bila tidak ada,
 *   tombol disembunyikan + catatan singkat (mengunduh .rar / halaman
 *   file-host bukan mengunduh video — jangan dipalsukan).
 * - Baris peringatan = peringatan data seluler (teks asli) — tampil
 *   hanya bila TIDAK di WiFi (sama seperti gerbang WiFi di player).
 *   Teks pastinya diputuskan Faygo (PRD item 11); bila berubah, ganti
 *   teksnya saja — struktur dialog tidak berubah.
 * - Batal / ketuk di luar dialog = tutup, tidak terjadi apa-apa.
 * - Gerbang kill switch TETAP dicek pemanggil SEBELUM dialog
 *   (openPlayer di DetailActivity/EpisodeActivity) — dialog ini tidak
 *   mengecek saklar.
 */
object EpisodeModeDialog {

    fun show(
        activity: Activity,
        animeTitle: String,
        episode: Int,
        downloadUrl: String?,
        themeResId: Int,
        onStreaming: () -> Unit
    ) {
        val binding = DialogEpisodeModeBinding.inflate(activity.layoutInflater)
        // Peringatan data seluler hanya bila tidak di WiFi.
        binding.modeWarning.visibility =
            if (activity.isOnWifi()) View.GONE else View.VISIBLE
        if (downloadUrl == null) {
            binding.modeDownloadBtn.visibility = View.GONE
            binding.modeNoDownloadNote.visibility = View.VISIBLE
        }
        val dialog = AlertDialog.Builder(activity, themeResId)
            .setView(binding.root)
            .setCancelable(true)
            .create()
        binding.modeStreamingBtn.setOnClickListener {
            dialog.dismiss()
            onStreaming()
        }
        binding.modeDownloadBtn.setOnClickListener {
            dialog.dismiss()
            val url = downloadUrl ?: return@setOnClickListener
            enqueueDownload(activity, url, animeTitle, episode)
        }
        binding.modeCancelBtn.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    /**
     * Antre unduhan Pixeldrain lewat DownloadManager — kembaran
     * VideoPlayActivity.downloadSource (tujuan + sanitasi judul sama).
     * Unduhan berjalan di latar belakang; pemanggil TIDAK ditutup
     * (pengguna tetap di daftar episode).
     */
    private fun enqueueDownload(
        context: Context,
        url: String,
        animeTitle: String,
        episode: Int
    ) {
        try {
            // Sanitasi judul: ':' '/' '?' dll. membuat tujuan
            // DownloadManager tidak valid ("Re:Zero", "Fate/stay night").
            val safeTitle = animeTitle.replace(Regex("[^a-zA-Z0-9 _.-]"), "_")
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle("$animeTitle - ${context.getString(R.string.episode_label, episode)}")
                .setDescription(context.getString(R.string.unduh))
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "AnimLovers/$safeTitle-Ep-$episode.mp4"
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                request.setAllowedNetworkTypes(
                    DownloadManager.Request.NETWORK_WIFI or
                        DownloadManager.Request.NETWORK_MOBILE
                )
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            context.toast(context.getString(R.string.unduhan_dimulai))
        } catch (e: Exception) {
            context.toast(context.getString(R.string.unduhan_gagal))
        }
    }
}
