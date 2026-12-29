package com.kingzcheung.xime.speech

internal data class Region(val f0: Int, val f1: Int, val s0: Int, val s1: Int)

/** Maximal differing spans between [a] (first pass) and [b] (second pass), from one Levenshtein alignment. */
internal fun diffRegions(a: List<String>, b: List<String>): List<Region> {
    val n = a.size; val m = b.size
    val d = Array(n + 1) { IntArray(m + 1) }
    for (i in 0..n) d[i][0] = i
    for (j in 0..m) d[0][j] = j
    for (i in 1..n) for (j in 1..m)
        d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
    val ops = CharArray(n + m); var k = 0
    var i = n; var j = m
    while (i > 0 || j > 0) {
        if (i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1) {
            ops[k++] = if (a[i - 1] == b[j - 1]) '=' else 'S'; i--; j--
        } else if (i > 0 && d[i][j] == d[i - 1][j] + 1) { ops[k++] = 'D'; i-- }
        else { ops[k++] = 'I'; j-- }
    }
    val out = mutableListOf<Region>()
    var ai = 0; var bi = 0; var startA = -1; var startB = -1
    for (x in k - 1 downTo 0) {
        val op = ops[x]
        if (op == '=') {
            if (startA >= 0) { out += Region(startA, ai, startB, bi); startA = -1 }
            ai++; bi++; continue
        }
        if (startA < 0) { startA = ai; startB = bi }
        if (op == 'S' || op == 'D') ai++
        if (op == 'S' || op == 'I') bi++
    }
    if (startA >= 0) out += Region(startA, ai, startB, bi)
    return out
}
