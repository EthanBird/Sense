package io.github.ethanbird.senseime.brain.runtime

/** A fixed 24×14 mosaic, not a transferable full-size screenshot. Fits a 450-byte tool field. */
internal object BrowserMosaic {
    const val WIDTH = 24
    const val HEIGHT = 14
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    fun pack(pixels: IntArray): String? {
        require(pixels.size == WIDTH * HEIGHT)
        val first = pixels[0]
        if (pixels.all { it == first }) return null
        return buildString {
            append("m1:")
            for (v in pixels) {
                val i = ((v ushr 18) and 48) or ((v ushr 12) and 12) or ((v ushr 6) and 3)
                append(ALPHABET[i])
            }
        }
    }
}
