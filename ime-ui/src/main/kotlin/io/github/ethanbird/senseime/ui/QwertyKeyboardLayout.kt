package io.github.ethanbird.senseime.ui

import android.graphics.RectF

/** Current four-row QWERTY primary-layout adapter. */
internal object QwertyKeyboardLayout : KeyboardLetterLayout {
    override fun appendKeys(
        request: KeyboardLetterLayoutRequest,
        metrics: KeyboardMetrics,
        output: MutableList<Key>,
    ) {
        var top = request.chromeBottom + metrics.dp(7f)
        val bottom = request.viewHeight - metrics.systemBarHeight - metrics.dp(7f)
        val start = output.size
        val digits = metrics.typing.numberRow && bottom - top >= metrics.dp(204f)
        val rows = if (digits) 5 else 4
        val rowHeight = (bottom - top - metrics.keyGap * (rows - 1)) / rows
        if (
            rowHeight <= 0f ||
            request.viewWidth <= metrics.horizontalPadding * 2f
        ) {
            return
        }

        if (digits) {
            val w = (request.viewWidth - 2 * metrics.horizontalPadding - 9 * metrics.keyGap) / 10
            "1234567890".forEachIndexed { i, c ->
                val x = metrics.horizontalPadding + i * (w + metrics.keyGap)
                output += Key(c.toString(), KeyAction.CommitText(c.toString()), RectF(x, top, x + w, top + rowHeight))
            }
            top += rowHeight + metrics.keyGap
        }
        appendLetterRow(
            characters = "qwertyuiop",
            y = top,
            rowHeight = rowHeight,
            extraInset = 0f,
            request = request,
            metrics = metrics,
            output = output,
        )
        appendLetterRow(
            characters = "asdfghjkl",
            y = top + rowHeight + metrics.keyGap,
            rowHeight = rowHeight,
            extraInset = metrics.dp(18f),
            request = request,
            metrics = metrics,
            output = output,
        )
        appendWeightedRowKeys(
            items = KeyboardLayoutContract.thirdLetterRow(
                shifted = request.shifted,
                chineseMode = request.chineseMode,
                pinyinCompositionActive = request.pinyinCompositionActive &&
                    request.legendMode == PrimaryKeyboardLegendMode.SWIPE_HINTS,
            ),
            viewWidth = request.viewWidth,
            y = top + 2f * (rowHeight + metrics.keyGap),
            rowHeight = rowHeight,
            swipeMode = request.swipeMode,
            metrics = metrics,
            output = output,
            visualLegendResolver = { keyCode, swipeOutput ->
                when (request.legendMode) {
                    PrimaryKeyboardLegendMode.SWIPE_HINTS -> swipeOutput
                    PrimaryKeyboardLegendMode.WUBI_86_ROOTS -> if (keyCode in 'a'.code..'z'.code) {
                        Wubi86KeyLegend.forKey(keyCode.toChar())
                    } else {
                        swipeOutput
                    }
                }
            },
        )
        appendWeightedRowKeys(
            items = KeyboardLayoutContract.functionRow(request.chineseMode),
            viewWidth = request.viewWidth,
            y = top + 3f * (rowHeight + metrics.keyGap),
            rowHeight = rowHeight,
            swipeMode = request.swipeMode,
            metrics = metrics,
            output = output,
        )
        val hand = metrics.typing.hand
        if (hand != io.github.ethanbird.senseime.config.HandLayout.FULL || metrics.typing.edgeDp > 0) {
            val wanted = if (hand == io.github.ethanbird.senseime.config.HandLayout.FULL) request.viewWidth.toFloat()
                else request.viewWidth * .82f
            val outer = maxOf(wanted, metrics.dp(295f)).coerceAtMost(request.viewWidth.toFloat())
            val inset = minOf(metrics.dp(metrics.typing.edgeDp.toFloat()), ((outer - metrics.dp(282f)) / 2f).coerceAtLeast(0f))
            val span = outer - 2 * inset
            val offset = inset + if (hand == io.github.ethanbird.senseime.config.HandLayout.RIGHT) request.viewWidth - outer else 0f
            for (i in start until output.size) with(output[i].bounds) {
                left = offset + left * span / request.viewWidth
                right = offset + right * span / request.viewWidth
            }
        }
    }

    private fun appendLetterRow(
        characters: String,
        y: Float,
        rowHeight: Float,
        extraInset: Float,
        request: KeyboardLetterLayoutRequest,
        metrics: KeyboardMetrics,
        output: MutableList<Key>,
    ) {
        val left = metrics.horizontalPadding + extraInset
        val right = request.viewWidth - metrics.horizontalPadding - extraInset
        val itemWidth =
            (right - left - metrics.keyGap * (characters.length - 1)) / characters.length
        if (itemWidth <= 0f) return

        characters.forEachIndexed { index, character ->
            val x = left + index * (itemWidth + metrics.keyGap)
            val swipeOutput = SwipeCharacterMap.forKey(character.code, request.swipeMode)
            val visualLegend = when (request.legendMode) {
                PrimaryKeyboardLegendMode.SWIPE_HINTS -> swipeOutput
                PrimaryKeyboardLegendMode.WUBI_86_ROOTS -> Wubi86KeyLegend.forKey(character)
            }
            output += Key(
                label = KeyboardLayoutContract.letterLabel(
                    character = character,
                    chineseMode = request.chineseMode,
                    shifted = request.shifted,
                ),
                action = KeyAction.EmitKey(character.code),
                bounds = RectF(x, y, x + itemWidth, y + rowHeight),
                visualLegend = visualLegend,
                swipeOutput = swipeOutput,
            )
        }
    }
}
