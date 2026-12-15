package com.example.galleryai1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * [siglipPreprocess] — 파이썬 검증에 쓴 PIL `Image.resize(BILINEAR)`과 같은 값이 나오는지,
 * 채널 순서(R,G,B)와 정규화(x*2/255-1)가 맞는지 확인한다. 정답값은 PIL 12.3로 계산했다.
 */
class SiglipPreprocessTest {

    // 7x5 합성 이미지(파이썬 쪽과 같은 식)
    private val w = 7
    private val h = 5
    private val argb = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val r = (x * 37 + y * 11) % 256
        val g = (x * 5 + y * 71 + 13) % 256
        val b = (x * x * 3 + y * 29 + 101) % 256
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun assertMatchesPil(out: FloatArray, size: Int, expected: List<List<Int>>) {
        val plane = size * size
        var maxLevelDiff = 0f
        for (c in 0 until 3) for (i in 0 until plane) {
            val level = (out[c * plane + i] + 1f) * 255f / 2f
            maxLevelDiff = maxOf(maxLevelDiff, abs(level - expected[c][i]))
        }
        // PIL은 고정소수점(22비트)으로 계산해서 드물게 반올림이 1단계 다를 수 있다.
        assertTrue("PIL 대비 최대 차이 $maxLevelDiff 단계", maxLevelDiff <= 1.0001f)
    }

    @Test
    fun `축소 - PIL BILINEAR와 일치`() {
        // 정사각 출력만 지원하므로 3x3(가로·세로 모두 축소) 케이스로 검증
        val out = siglipPreprocess(argb, w, h, 3)
        assertEquals(3 * 9, out.size)
        assertMatchesPil(
            out, 3,
            listOf(
                listOf(37, 116, 195, 54, 133, 212, 71, 150, 177),
                listOf(47, 58, 69, 159, 170, 161, 124, 135, 107),
                listOf(117, 143, 194, 163, 186, 145, 209, 185, 53)
            )
        )
    }

    @Test
    fun `채널 순서는 R G B, 범위는 -1~1`() {
        val red = IntArray(4) { 0xFFFF0000.toInt() }
        val out = siglipPreprocess(red, 2, 2, 2)
        assertEquals(1f, out[0], 1e-6f)   // R 평면
        assertEquals(-1f, out[4], 1e-6f)  // G 평면
        assertEquals(-1f, out[8], 1e-6f)  // B 평면
    }

    @Test
    fun `계수는 정규화돼 합이 1`() {
        for ((_, weights) in pilBilinearCoefficients(1000, 256)) assertEquals(1.0, weights.sum(), 1e-9)
        for ((_, weights) in pilBilinearCoefficients(100, 256)) assertEquals(1.0, weights.sum(), 1e-9)
    }
}
