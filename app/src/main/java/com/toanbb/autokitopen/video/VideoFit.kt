package com.toanbb.autokitopen.video

internal fun fitSize(cw: Int, ch: Int, vw: Int, vh: Int): Pair<Int, Int> {
    if (cw <= 0 || ch <= 0 || vw <= 0 || vh <= 0) return cw to ch
    return if (cw.toLong() * vh <= ch.toLong() * vw) {
        cw to (cw.toLong() * vh / vw).toInt()
    } else {
        (ch.toLong() * vw / vh).toInt() to ch
    }
}
