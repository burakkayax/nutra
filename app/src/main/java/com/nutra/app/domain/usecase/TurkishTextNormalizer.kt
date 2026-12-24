package com.nutra.app.domain.usecase

object TurkishTextNormalizer {
    fun normalize(input: String): String {
        if (input.isBlank()) return ""
        val len = input.length
        val sb = StringBuilder(len)
        var prevSpace = true
        for (i in 0 until len) {
            val ch = input[i]
            // Collapse apostrophes inside brand/food names (e.g. "Lay's" / "Lay’s" -> "lays")
            if (ch == '\'' || ch == '’' || ch == '‘' || ch == '`') {
                continue
            }
            val isDecimalComma = ch == ',' && i > 0 && i + 1 < len &&
                input[i - 1].isDigit() && input[i + 1].isDigit()
            val isSeparator = ch.isWhitespace() ||
                (ch == ',' && !isDecimalComma) ||
                ch == ';' || ch == '(' || ch == ')' || ch == '[' || ch == ']' ||
                ch == '/' || ch == '-' || ch == '–' || ch == '—' || ch == '&' || ch == '·'
            if (isSeparator) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
                continue
            }
            prevSpace = false
            val mapped = when (ch) {
                'ı', 'I', 'i', 'İ', 'î', 'Î' -> 'i'
                'ğ', 'Ğ' -> 'g'
                'ü', 'Ü', 'û', 'Û' -> 'u'
                'ş', 'Ş' -> 's'
                'ö', 'Ö' -> 'o'
                'ç', 'Ç' -> 'c'
                'â', 'Â' -> 'a'
                else -> ch.lowercaseChar()
            }
            sb.append(mapped)
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    fun tokenizeNormalized(normalizedQuery: String): List<String> {
        if (normalizedQuery.isEmpty()) return emptyList()
        val firstSpace = normalizedQuery.indexOf(' ')
        if (firstSpace < 0) return listOf(normalizedQuery)
        val tokens = ArrayList<String>(4)
        var start = 0
        val len = normalizedQuery.length
        while (start < len) {
            while (start < len && normalizedQuery[start] == ' ') start++
            if (start >= len) break
            var end = normalizedQuery.indexOf(' ', start)
            if (end < 0) end = len
            tokens.add(normalizedQuery.substring(start, end))
            start = end + 1
        }
        return tokens
    }

    fun matchesNormalizedTokens(normalizedTarget: String, tokens: List<String>): Boolean {
        for (i in tokens.indices) {
            if (!normalizedTarget.contains(tokens[i])) return false
        }
        return true
    }

    private val VOWEL_DROP_STEMS = mapOf(
        "gogsu" to "gogus",
        "gogsun" to "gogus",
        "gogsunden" to "gogus",
        "agzi" to "agiz",
        "burnu" to "burun",
        "bagri" to "bagir",
        "karn" to "karin",
    )

    private val POSSESSIVE_CASE_SUFFIXES = arrayOf(
        "larindan", "lerinden", "larina", "lerine", "larini", "lerini",
        "ndan", "nden", "nin", "nun", "lari", "leri",
        "dan", "den", "tan", "ten", "yla", "yle",
        "un", "in", "si", "su", "li", "lu", "la", "le", "da", "de",
        "a", "e", "i", "u",
    )

    /**
     * Canonicalizes common Turkish consonant softenings (`k<->g`, `t<->d`, `p<->b`, `c<->c`),
     * vowel drops (`gogsu -> gogus`), and light trailing case/possessive suffixes for search recall.
     */
    fun canonicalizeTurkishStem(token: String): String {
        if (token.length < 3) return token
        VOWEL_DROP_STEMS[token]?.let { return it }
        var stem = token
        for (suffix in POSSESSIVE_CASE_SUFFIXES) {
            if (stem.length - suffix.length >= 4 && stem.endsWith(suffix)) {
                stem = stem.substring(0, stem.length - suffix.length)
                break
            }
        }
        VOWEL_DROP_STEMS[stem]?.let { return it }
        if (stem.length >= 4) {
            val last = stem[stem.length - 1]
            stem = when (last) {
                'g' -> stem.substring(0, stem.length - 1) + 'k'
                'd' -> stem.substring(0, stem.length - 1) + 't'
                'b' -> stem.substring(0, stem.length - 1) + 'p'
                else -> stem
            }
        }
        return stem
    }

    /**
     * Bounded optimal string alignment (Damerau-Levenshtein) distance returning `maxDist + 1`
     * early when two tokens cannot match within [maxDist] edits/transpositions.
     */
    fun damerauLevenshteinDistance(a: String, b: String, maxDist: Int): Int {
        if (a == b) return 0
        val la = a.length
        val lb = b.length
        if (kotlin.math.abs(la - lb) > maxDist) return maxDist + 1
        if (la == 0) return if (lb <= maxDist) lb else maxDist + 1
        if (lb == 0) return if (la <= maxDist) la else maxDist + 1

        var prevPrev = IntArray(lb + 1)
        var prev = IntArray(lb + 1) { it }
        var curr = IntArray(lb + 1)
        for (i in 1..la) {
            curr[0] = i
            var rowMin = i
            val ca = a[i - 1]
            for (j in 1..lb) {
                val cb = b[j - 1]
                val cost = if (ca == cb) 0 else 1
                var best = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost,
                )
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                    val trans = prevPrev[j - 2] + 1
                    if (trans < best) best = trans
                }
                curr[j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > maxDist) return maxDist + 1
            val tmp = prevPrev
            prevPrev = prev
            prev = curr
            curr = tmp
        }
        return prev[lb]
    }

    /**
     * Computes a match quality score in `0.0..1.0` for [queryToken] against [targetTokens]
     * supporting exact match, word prefix, Turkish stem normalization, substring, and
     * bounded Damerau-Levenshtein fuzzy typo tolerance.
     */
    fun tokenMatchScore(
        normalizedTarget: String,
        targetTokens: List<String>,
        queryToken: String,
    ): Double {
        if (queryToken.isEmpty()) return 0.0
        var best = 0.0
        val qStem = if (queryToken.length >= 4) canonicalizeTurkishStem(queryToken) else queryToken
        val maxDist = when {
            queryToken.length >= 7 -> 2
            queryToken.length in 4..6 -> 1
            else -> 0
        }

        for (i in targetTokens.indices) {
            val tok = targetTokens[i]
            if (tok == queryToken) return 1.0
            if (tok.startsWith(queryToken)) {
                if (0.85 > best) best = 0.85
                continue
            }
            if (qStem.length >= 3 && tok.length >= 3) {
                val tStem = canonicalizeTurkishStem(tok)
                if (tStem == qStem || tStem.startsWith(qStem) || (qStem.length >= 4 && tok.startsWith(qStem))) {
                    if (0.78 > best) best = 0.78
                    continue
                }
            }
            if (maxDist > 0 && best < 0.45 && tok.length >= 3 && kotlin.math.abs(tok.length - queryToken.length) <= maxDist) {
                val sharesFirstChar = tok[0] == queryToken[0]
                val sharesTransposedStart = tok.length >= 2 && queryToken.length >= 2 &&
                    tok[0] == queryToken[1] && tok[1] == queryToken[0]
                if (sharesFirstChar || sharesTransposedStart) {
                    val dist = damerauLevenshteinDistance(tok, queryToken, maxDist)
                    if (dist <= maxDist) {
                        val fuzzyScore = if (dist == 1) 0.45 else 0.30
                        if (fuzzyScore > best) best = fuzzyScore
                    }
                }
            }
        }
        if (best < 0.65 && normalizedTarget.contains(queryToken)) {
            best = 0.65
        }
        return best
    }
}
