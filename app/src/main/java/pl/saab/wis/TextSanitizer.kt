package pl.saab.wis

object TextSanitizer {

    // Pary (mojibake -> poprawny znak Unicode) dla UTF-8 błędnie odczytanego jako CP1252 / CP1250 / Latin-1
    private val REPLACEMENTS: Array<Pair<String, String>> = arrayOf(
        // Em dash (—), E2 80 94
        "\u00e2\u20ac\u201d" to "\u2014", // â€” (CP1252 / CP1250)
        "\u00e2\u0080\u0094" to "\u2014", // Latin-1
        // En dash (–), E2 80 93
        "\u00e2\u20ac\u201c" to "\u2013", // â€“ (CP1252 / CP1250)
        "\u00e2\u0080\u0093" to "\u2013", // Latin-1
        // Apostrof / prawy cudzysłów pojedynczy (’), E2 80 99
        "\u00e2\u20ac\u2122" to "\u2019", // â€™ (CP1252 / CP1250)
        "\u00e2\u0080\u0099" to "\u2019", // Latin-1
        // Lewy cudzysłów pojedynczy (‘), E2 80 98
        "\u00e2\u20ac\u02dc" to "\u2018", // â€˜ (CP1252)
        "\u00e2\u0080\u0098" to "\u2018", // Latin-1
        // Lewy cudzysłów podwójny (“), E2 80 9C
        "\u00e2\u20ac\u0153" to "\u201c", // â€œ (CP1252)
        "\u00e2\u20ac\u015b" to "\u201c", // â€ś (CP1250)
        "\u00e2\u0080\u009c" to "\u201c", // Latin-1
        // Prawy cudzysłów podwójny (”), E2 80 9D
        "\u00e2\u20ac\u0165" to "\u201d", // â€ť (CP1250)
        "\u00e2\u20ac\u009d" to "\u201d", // CP1252 fallback
        "\u00e2\u0080\u009d" to "\u201d", // Latin-1
        // Wielokropek (…), E2 80 A6
        "\u00e2\u20ac\u00a6" to "\u2026", // â€¦
        "\u00e2\u0080\u00a6" to "\u2026",
        // Punkt / wypunktowanie (•), E2 80 A2
        "\u00e2\u20ac\u00a2" to "\u2022", // â€¢ (CP1252 / Latin-1)
        "\u00e2\u20ac\u02d8" to "\u2022", // â€˘ (CP1250)
        "\u00e2\u0080\u00a2" to "\u2022",
        // Pozostałe częste symbole techniczne
        "\u00c2\u00a0" to "\u00a0",       // Â  -> NBSP
        "\u00c2\u00b0" to "\u00b0",       // Â° -> °
        "\u00c2\u00b1" to "\u00b1",       // Â± -> ±
        "\u00c2\u00b5" to "\u00b5",       // Âµ -> µ
        "\u00c2\u00b7" to "\u00b7",       // Â· -> ·
        "\u00c2\u00ae" to "\u00ae",       // Â® -> ®
        "\u00c2\u00a9" to "\u00a9",       // Â© -> ©
        "\u00c3\u2014" to "\u00d7",       // Ã— -> × (CP1252)
        "\u0102\u2014" to "\u00d7",       // Ă— -> × (CP1250)
        "\u00c3\u0097" to "\u00d7",       // Latin-1 ×
        "\u00ce\u00a9" to "\u03a9",       // Î© -> Ω
        "\u00ef\u00bb\u00bf" to "",       // UTF-8 BOM jako tekst
        "\ufeff" to ""                      // UTF-8 BOM znak
    )

    fun fixMojibake(input: String): String {
        if (input.isEmpty()) return input
        var hasMarker = false
        for (i in input.indices) {
            val ch = input[i]
            if (ch == '\u00e2' || ch == '\u00c2' || ch == '\u00c3' ||
                ch == '\u0102' || ch == '\u00ce' || ch == '\u00ef' || ch == '\ufeff'
            ) {
                hasMarker = true
                break
            }
        }
        if (!hasMarker) return input

        var out = input
        for ((bad, good) in REPLACEMENTS) {
            if (out.contains(bad)) {
                out = out.replace(bad, good)
            }
        }
        return out
    }

    /**
     * Szybkie sprawdzenie surowych bajtów UTF-8 (bez alokacji Stringa),
     * czy plik HTML zawiera ślady błędnego kodowania (mojibake).
     */
    fun hasMojibakeSignature(bytes: ByteArray): Boolean {
        val n = bytes.size
        var i = 0
        while (i < n - 1) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b0 == 0xC3 && (b1 == 0xA2 || b1 == 0x82 || b1 == 0x83 || b1 == 0x8E)) return true
            if (b0 == 0xC4 && b1 == 0x82) return true // Ă
            if (b0 == 0xEF && i + 2 < n && b1 == 0xBB && (bytes[i + 2].toInt() and 0xFF) == 0xBF) return true
            i++
        }
        return false
    }
}
