package animelovers.rebornhd.data.repo.extract

/**
 * Decoder Dean Edwards packer — SATU implementasi dipakai bersama
 * VidHide (morencius.com / vidhidevip.com) + vip69.mecdn.website
 * (riset R3-2 §2.2/§2.3, PRD REVISI 5 R3-2, urutan riset §4 item 1).
 *
 * Bentuk yang di-decode:
 *   eval(function(p,a,c,k,e,d){...}('...',RADIX,COUNT,'...'.split('|'),0,{}))
 * atau tanpa argumen terakhir: ...split('|'))) — teramati pada
 * halaman morencius asli.
 * dengan RADIX 36 (VidHide) atau 62 (vip69 — fungsi e() kustom:
 * digit 36..61 = 'A'..'Z' via fromCharCode(c+29)).
 *
 * Algoritma = unpacker klasik: ganti tiap kata bernomor < COUNT di
 * string ter-packing dengan kata kunci ke-`c` (dari besar ke kecil),
 * batas kata `\b`. Fungsi ini MURNI (tanpa jaringan) supaya harness
 * bisa mengujinya — terbukti pada halaman asli VidHide (radix 36,
 * 525 kata kunci) + vip69 (radix 62, 110 kata kunci) saat riset.
 */
object PackerDecoder {

    /**
     * Unpack satu blok packer dari HTML. Null bila tidak ada blok
     * packer / radix di luar 2..62 / jumlah kata kunci tidak masuk akal.
     *
     * Parsing dilakukan dengan pindai manual (indexOf + hitung
     * backslash), BUKAN regex: pola regex `((?:\\.|[^'\\])*)` pada
     * string ter-packing belasan KB membuat java.util.regex rekursi
     * per karakter sampai StackOverflowError (terbukti di harness).
     * Bentuk yang dicari:
     *   eval(function(p,a,c,k,e,d){...}('...',RADIX,COUNT,'...'.split('|')...)
     */
    fun unpack(html: String): String? {
        val evalIdx = html.indexOf("eval(function(p,a,c,k,e,d){")
        if (evalIdx < 0) return null
        // Ekor panggilan bisa `.split('|'),0,{})` (standar) ATAU
        // `.split('|')))` (argumen ,0,{} dihilangkan — teramati pada
        // halaman morencius asli). Cari tiap kemunculan `.split('|')`
        // dan coba parse mundur dari sana; yang pertama lolos dipakai.
        // (String ter-packing sendiri bisa mengandung `.split('|')` —
        // parse mundur dari kemunculan itu gagal lalu lanjut.)
        var searchFrom = evalIdx
        while (true) {
            val splitIdx = html.indexOf(".split('|')", searchFrom)
            if (splitIdx < 0) return null
            val result = tryUnpackAt(html, splitIdx)
            if (result != null) return result
            searchFrom = splitIdx + 1
        }
    }

    /** Coba unpack dengan `.split('|')` di `splitIdx` sebagai jangkar. */
    private fun tryUnpackAt(html: String, splitIdx: Int): String? {
        // String kata kunci: '...' tepat sebelum .split.
        val kwEnd = splitIdx - 1
        if (kwEnd < 0 || html[kwEnd] != '\'') return null
        val kwStart = findStringStart(html, kwEnd) ?: return null
        val keywordsRaw = html.substring(kwStart + 1, kwEnd)
        // Sebelumnya: ',COUNT,' lalu ',RADIX,' lalu 'PACKED'.
        var i = kwStart - 1
        if (i < 0 || html[i] != ',') return null
        i--
        val countEnd = i + 1
        while (i >= 0 && html[i].isDigit()) i--
        val count = html.substring(i + 1, countEnd).toIntOrNull() ?: return null
        if (i < 0 || html[i] != ',') return null
        i--
        val radixEnd = i + 1
        while (i >= 0 && html[i].isDigit()) i--
        val radix = html.substring(i + 1, radixEnd).toIntOrNull() ?: return null
        if (i < 0 || html[i] != ',') return null
        i--
        if (i < 0 || html[i] != '\'') return null
        val packedEnd = i
        val packedStart = findStringStart(html, packedEnd) ?: return null
        if (packedStart < 2 || html[packedStart - 1] != '(' ||
            html[packedStart - 2] != '}'
        ) return null
        if (radix !in 2..62 || count <= 0 || count > 10000) return null
        var p = jsUnescape(html.substring(packedStart + 1, packedEnd))
        val keywords = jsUnescape(keywordsRaw).split('|')
        var c = count
        while (c > 0) {
            c--
            if (c < keywords.size) {
                val kw = keywords[c]
                if (kw.isNotEmpty()) {
                    val token = packerToken(c, radix)
                    // Lambda (bukan string ganti) supaya '$' / '\' di
                    // kata kunci tidak ditafsir sebagai grup regex.
                    p = p.replace(Regex("\\b" + Regex.escape(token) + "\\b")) { kw }
                }
            }
        }
        return p
    }

    /**
     * Cari tanda kutip PEMBUKA string yang ditutup `endQuote`
     * (endQuote menunjuk ke ' penutup). Pindai mundur; tanda kutip
     * yang didahului backslash GANJIL adalah escape (\') dan dilewati.
     */
    private fun findStringStart(html: String, endQuote: Int): Int? {
        var i = endQuote - 1
        while (i >= 0) {
            if (html[i] == '\'') {
                var backslashes = 0
                var j = i - 1
                while (j >= 0 && html[j] == '\\') {
                    backslashes++
                    j--
                }
                if (backslashes % 2 == 0) return i
            }
            i--
        }
        return null
    }

    /**
     * Token kata ke-`value` pada radix `radix` — cerminan fungsi e()
     * packer: (c<a?'':e(parseInt(c/a)))+((c=c%a)>35?
     * fromCharCode(c+29):c.toString(36)). Digit 0..35 = 0-9a-z
     * (toString(36)); 36..61 = A-Z (fromCharCode(c+29) = 65..90).
     */
    fun packerToken(value: Int, radix: Int): String {
        val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        if (value < radix) return digits[value].toString()
        return packerToken(value / radix, radix) + digits[value % radix]
    }

    /**
     * Unescape literal string JavaScript (\n \r \t \' \" \\ \/ \uXXXX
     * \xXX; escape tak dikenal → karakternya sendiri). Dipakai untuk
     * string ter-packing + daftar kata kunci sebelum di-unpack.
     */
    fun jsUnescape(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                val n = raw[i + 1]
                when (n) {
                    'n' -> { out.append('\n'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    '\'', '"', '\\', '/' -> { out.append(n); i += 2 }
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (hex.length == 4 && code != null) {
                            out.append(code.toChar()); i += 6
                        } else {
                            out.append(c); i++
                        }
                    }
                    'x' -> {
                        val hex = raw.substring(i + 2, minOf(i + 4, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (hex.length == 2 && code != null) {
                            out.append(code.toChar()); i += 4
                        } else {
                            out.append(c); i++
                        }
                    }
                    else -> { out.append(n); i += 2 }
                }
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }
}
