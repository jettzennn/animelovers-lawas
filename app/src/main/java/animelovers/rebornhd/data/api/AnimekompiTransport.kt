package animelovers.rebornhd.data.api

import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Dilempar saat Animekompi menjawab HTTP 429.
 * Pemanggil WAJIB menampilkan pesan rate limit dan TIDAK me-retry —
 * batas rate limit v11 tidak didokumentasikan; disiplin 45/menit
 * dipertahankan sebagai pengaman default (lihat Constants).
 */
class RateLimitException(
    message: String = "Terlalu banyak permintaan"
) : Exception(message)

/**
 * Error HTTP yang BUKAN 429 — dilempar transport agar repository
 * bisa membedakan 5xx (retry + backoff, seperti dulu) dari kode lain
 * (403/404/dll — IOException langsung, tanpa retry).
 *
 * Sengaja BUKAN IOException: bila ini IOException, callWithRetry akan
 * me-retry SEMUA kode HTTP (termasuk 403) 3× dengan backoff — perilaku
 * berubah (gagal instan v2.0.0/2.0.1 jadi gagal lambat).
 */
class SankaHttpException(val statusCode: Int) : Exception("Sanka menjawab $statusCode")

/**
 * Alasan gagal transport yang JELAS — semuanya IOException supaya
 * repository tetap me-retry 3× seperti dulu (callWithRetry hanya
 * me-retry IOException). Bedanya dari v2.0.2: jenisnya bisa dibedakan
 * (bukan satu IOException generik), jadi toast bisa menulis alasannya
 * dan logcat bisa dibaca tanpa menebak.
 */
class SankaTimeoutException : IOException("Batas waktu Sanka habis")

class SankaUnreachableException : IOException("Sanka tidak bisa dijangkau")

class SankaEmptyResponseException : IOException("Respons kosong dari Sanka")

class SankaUnreadableResponseException : IOException("Respons Sanka tidak bisa dibaca")

/**
 * Animekompi menjawab TAPI bodinya tanpa data (v2.0.4) — mis. body
 * {"status":"error","message":"..."} dengan HTTP 200. Status + message
 * asli ikut dibawa supaya toast bisa menulis penyebabnya.
 *
 * IOException supaya aturan retry lama tetap berlaku.
 */
class SankaApiErrorException(val status: String?, override val message: String?) :
    IOException("Sanka menjawab tanpa data (status=$status, message=$message)")

/** Pemetaan kode HTTP → exception (sama seperti callWithRetry lama). */
internal fun exceptionForStatus(statusCode: Int): Exception =
    if (statusCode == 429) RateLimitException() else SankaHttpException(statusCode)

/**
 * Jeda throttle sebelum request berikutnya (ms): 0 bila ini request
 * pertama atau jeda sudah tercapai. Murni (bisa diuji tanpa Android).
 */
internal fun computeThrottleWaitMs(nowMs: Long, lastStartMs: Long, minIntervalMs: Long): Long {
    if (lastStartMs <= 0L) return 0L
    return (minIntervalMs - (nowMs - lastStartMs)).coerceAtLeast(0L)
}

/**
 * Alasan gagal yang bisa dibaca user untuk toast (v2.0.3; v2.0.4:
 * SankaApiErrorException + catch-all).
 *
 * null HANYA untuk RateLimitException — sudah ditangani terpisah
 * (pesan khusus) di tiap layar dan TIDAK PERNAH lewat sini. Mulai
 * v2.0.4 TIDAK ADA lagi kegagalan yang jatuh ke toast generik tanpa
 * nama: exception yang belum dipetakan pun menampilkan nama kelas +
 * pesannya (catch-all), supaya uji HP berikutnya langsung menyebut
 * penyebab sebenarnya, bukan "Gagal memuat" buta.
 */
fun sankaErrorReason(e: Exception): String? = when (e) {
    is RateLimitException -> null
    is SankaHttpException -> "server menjawab ${e.statusCode}"
    is SankaTimeoutException -> "batas waktu habis"
    is SankaUnreachableException -> "tidak bisa dijangkau"
    is SankaEmptyResponseException -> "respons kosong"
    is SankaUnreadableResponseException -> "respons tidak bisa dibaca"
    is JsonSyntaxException -> "data tidak bisa dibaca"
    is SankaApiErrorException -> "Sanka: ${e.status ?: "?"} — ${e.message?.take(60) ?: "tanpa pesan"}"
    else -> "${e.javaClass.simpleName}: ${(e.message ?: "tanpa pesan").take(80)}"
}

/** Kontrak transport — mengambil JSON mentah untuk satu path relatif. */
interface SankaTransport {
    /**
     * Path relatif + query, mis. "api/home" atau
     * "api/anime?q=naruto&page=1".
     */
    suspend fun getJson(path: String): String

    /**
     * Tempel transport ke window Activity (v2.0.3 — khusus WebView).
     * Default: tidak ada — transport yang tidak memakai WebView
     * (OkHttp ini, FakeTransport di uji) tidak perlu berbuat apa-apa.
     * Boleh dipanggil berkali-kali (mis. tiap onCreate setelah rotasi).
     * Host null = lepas tempelan. MainActivity memanggilnya apa adanya;
     * antarmuka dipertahankan supaya MainActivity (beku) tidak berubah.
     */
    fun attachToWindow(activity: android.app.Activity?) {}
}

/**
 * Transport API Animekompi v11 lewat OkHttp polos (v2.0.15 — ganti
 * transport WebView lama yang DIHAPUS).
 *
 * KENAPA OkHttp bisa kembali: v11 tidak punya pendeteksi bot seperti
 * Plana di Sanka — tidak ada alasan memakai WebView. Dulu (v2.0.2)
 * OkHttp ditolak karena sidik TLS-nya diblokir Cloudflare dari IP HP
 * Faygo; endpoint v11 terverifikasi 200 lewat curl DAN OkHttp polos
 * tanpa header khusus (riset 2026-12-02).
 *
 * Timeout ikut pola yang sudah ada (v2.0.6 #4): connect 15 dtk /
 * baca 30 dtk (parameter timeoutMs — SANKA_READ_TIMEOUT_S × 1000) /
 * tulis 15 dtk. UA Chrome Android dipakai (bukan default "okhttp/…") —
 * server sebelumnya melihat UA Chrome dari WebView; bentuknya disamakan
 * supaya tidak ada yang berubah dari sisi server.
 *
 * DISIPLIN RATE LIMIT: throttle 1,4 dtk antar MULAINYA request + Mutex
 * (satu request dalam satu waktu) + cache repository tetap berlaku.
 * 429 → RateLimitException (tanpa retry); timeout baca →
 * SankaTimeoutException; host tak terjangkau / sambungan ditolak →
 * SankaUnreachableException; body kosong → SankaEmptyResponseException.
 * Pembatalan coroutine membatalkan panggilan OkHttp-nya.
 */
class AnimekompiTransport(
    private val baseUrl: String,
    private val minIntervalMs: Long,
    private val timeoutMs: Long
) : SankaTransport {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val mutex = Mutex()

    @Volatile
    private var lastStartMs = 0L

    override suspend fun getJson(path: String): String {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val waitMs = computeThrottleWaitMs(now, lastStartMs, minIntervalMs)
            if (waitMs > 0) delay(waitMs)
            lastStartMs = System.currentTimeMillis()
            val url = baseUrl.trimEnd('/') + "/" + path.trimStart('/')
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            val response = try {
                execute(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw SankaTimeoutException()
            } catch (e: UnknownHostException) {
                throw SankaUnreachableException()
            } catch (e: ConnectException) {
                throw SankaUnreachableException()
            }
            response.use {
                if (!it.isSuccessful) throw exceptionForStatus(it.code)
                val body = it.body?.string()
                if (body.isNullOrBlank()) throw SankaEmptyResponseException()
                return body
            }
        }
    }

    /**
     * Panggilan OkHttp asinkron yang dijembatani ke coroutine —
     * pembatalan coroutine membatalkan panggilan (bukan menunggu
     * timeout 30 dtk seperti execute() yang diblokir).
     */
    private suspend fun execute(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response)
                }
            })
        }

    companion object {
        /**
         * UA Chrome Android (bentuk yang sama dengan OKRU_USER_AGENT di
         * PlayerRepository) — server v11 sebelumnya melihat UA Chrome
         * dari WebView; OkHttp default ("okhttp/…") tidak dipakai.
         */
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
