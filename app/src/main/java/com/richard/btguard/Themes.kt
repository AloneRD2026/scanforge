package com.richard.btguard

import android.graphics.Color

class Pal(
    val name: String,
    val bg: Int,
    val panel: Int,
    val line: Int,
    val accent: Int,
    val soft: Int,
    val muted: Int,
    val faint: Int
)

object Themes {
    private fun c(h: String): Int = Color.parseColor("#" + h)

    val ALL: List<Pal> = listOf(
        Pal("CYBER", c("070B14"), c("0B1424"), c("1B2A44"), c("22D3EE"), c("9FB6D6"), c("4B6A93"), c("10203A")),
        Pal("MATRIX", c("050A05"), c("0B150B"), c("1E3A1E"), c("A3E635"), c("B6C9A8"), c("5C7A4E"), c("0F200F")),
        Pal("PLASMA", c("0A0714"), c("130D24"), c("2C1F4D"), c("C084FC"), c("BBA8DD"), c("6B5A93"), c("1C1236")),
        Pal("SOLAR", c("0D0904"), c("1A1308"), c("3A2A10"), c("FBBF24"), c("D9C28A"), c("8A7240"), c("2A1E0A")),
        Pal("MAGENTA", c("120612"), c("1C0A1C"), c("4A1A4A"), c("F472B6"), c("E0B0CC"), c("8A4F78"), c("2E0F2E"))
    )

    fun of(i: Int): Pal = ALL[i.coerceIn(0, ALL.size - 1)]
}
