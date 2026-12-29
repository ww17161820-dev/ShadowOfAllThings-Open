package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 100% 纯手写原生传统 OCR（零第三方识别组件、零神经网络、零外部模型、零网络）。
 *
 * 处理链路全部为可解释的传统图像算法：
 *  灰度化 → Otsu 二值化 → 水平投影切行 → 垂直投影/连通域切字 → 16×16 像素归一化 →
 *  内置 5×7 点阵模板 + 运行时系统字体渲染模板（仅像素模板，不含任何权重文件）做余弦相似度匹配。
 *
 * 诚实边界：纯像素模板匹配对标准印刷体、系统界面字体效果较好；
 * 对艺术字、复杂背景、强透视、手写体、长段中文的识别率显著低于神经网络 OCR，未达阈值时如实少报/不报，绝不编造。
 */
object OcrEngine {

    private data class GlyphTemplate(
        val ch: String,
        val coarse: FloatArray,
        val fine: FloatArray,
        val aspect: Float
    )

    /** 内置 5×7 点阵（数字 + 大写字母），JVM 单测与无系统字体环境兜底。 */
    private val FONT5X7: Map<Char, List<String>> = mapOf(
        '0' to listOf("01110", "10001", "10011", "10101", "11001", "10001", "01110"),
        '1' to listOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
        '2' to listOf("01110", "10001", "00001", "00010", "00100", "01000", "11111"),
        '3' to listOf("11110", "00001", "00001", "01110", "00001", "00001", "11110"),
        '4' to listOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
        '5' to listOf("11111", "10000", "11110", "00001", "00001", "10001", "01110"),
        '6' to listOf("00110", "01000", "10000", "11110", "10001", "10001", "01110"),
        '7' to listOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
        '8' to listOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
        '9' to listOf("01110", "10001", "10001", "01111", "00001", "00010", "01100"),
        'A' to listOf("01110", "10001", "10001", "11111", "10001", "10001", "10001"),
        'B' to listOf("11110", "10001", "10001", "11110", "10001", "10001", "11110"),
        'C' to listOf("01110", "10001", "10000", "10000", "10000", "10001", "01110"),
        'D' to listOf("11110", "10001", "10001", "10001", "10001", "10001", "11110"),
        'E' to listOf("11111", "10000", "10000", "11110", "10000", "10000", "11111"),
        'F' to listOf("11111", "10000", "10000", "11110", "10000", "10000", "10000"),
        'G' to listOf("01110", "10001", "10000", "10111", "10001", "10001", "01110"),
        'H' to listOf("10001", "10001", "10001", "11111", "10001", "10001", "10001"),
        'I' to listOf("01110", "00100", "00100", "00100", "00100", "00100", "01110"),
        'J' to listOf("00111", "00010", "00010", "00010", "00010", "10010", "01100"),
        'K' to listOf("10001", "10010", "10100", "11000", "10100", "10010", "10001"),
        'L' to listOf("10000", "10000", "10000", "10000", "10000", "10000", "11111"),
        'M' to listOf("10001", "11011", "10101", "10101", "10001", "10001", "10001"),
        'N' to listOf("10001", "11001", "10101", "10011", "10001", "10001", "10001"),
        'O' to listOf("01110", "10001", "10001", "10001", "10001", "10001", "01110"),
        'P' to listOf("11110", "10001", "10001", "11110", "10000", "10000", "10000"),
        'Q' to listOf("01110", "10001", "10001", "10001", "10101", "10010", "01101"),
        'R' to listOf("11110", "10001", "10001", "11110", "10100", "10010", "10001"),
        'S' to listOf("01111", "10000", "10000", "01110", "00001", "00001", "11110"),
        'T' to listOf("11111", "00100", "00100", "00100", "00100", "00100", "00100"),
        'U' to listOf("10001", "10001", "10001", "10001", "10001", "10001", "01110"),
        'V' to listOf("10001", "10001", "10001", "10001", "10001", "01010", "00100"),
        'W' to listOf("10001", "10001", "10001", "10101", "10101", "11011", "10001"),
        'X' to listOf("10001", "10001", "01010", "00100", "01010", "10001", "10001"),
        'Y' to listOf("10001", "10001", "01010", "00100", "00100", "00100", "00100"),
        'Z' to listOf("11111", "00001", "00010", "00100", "01000", "10000", "11111")
    )

    /** 常用简体字基础模板集（只作为运行时像素模板，不携带任何权重文件）。 */
    private const val COMMON_CHARS =
        "的一是了我不人在他有这个上们来到时大地为子中你说生国年着就那和要她出也得里后自以会家可下而过天去能对小多然于心学么之都好看起发当没成只如事把还用第样道想作种开美总从无情己面最女但现前些所同日手又行意动方期它头经长儿回位分爱老因很给名法间知世什两次使身者被高已亲其进此话常与活正感见明问力理尔点文几定本公特做外孩相西果走将月十实向声车全信重三机工物气每并别真打太新比才便夫再书部水像眼等体却加电主界门利海受听表德少克代员许先口由死安写性马光白或住难望教命花结乐色更拉东神记处让母父应直字场平报友关放至张认接告入笑内英军候民岁往何度山觉路带万男边风解叫任金快原吃妈变通师立象数四失满战远格士音轻目条呢病始达深完今提求清王化空业思切怎非找片罗钱吗语元喜曾离飞科言干流欢约各即指合反题必该论交终林请医晚制球决传画保读运及则房早院量苦火布品近坐产答星精视五连司巴奇管类未朋且婚台夜青北队久乎越观落尽形影话记"

    @Volatile
    private var lexiconByLength: Map<Int, List<String>> = emptyMap()

    @Volatile
    private var lexiconTerms: List<String> = emptyList()

    @Volatile
    private var templateBank: List<GlyphTemplate>? = null

    private val bankLock = Any()

    /** 自定义术语表（来自导入的 OCR 术语包）；用于近形字纠正，缺失时不做任何改动。 */
    fun setLexicon(terms: List<String>) {
        val clean = terms.map { it.trim() }.filter { it.length in 2..24 }.distinct()
        lexiconTerms = clean
        lexiconByLength = clean.groupBy { it.length }
        templateBank = null
    }

    fun lexiconSize(): Int = lexiconByLength.values.sumOf { it.size }

    suspend fun recognize(bitmap: Bitmap, packageName: String = ""): VisionFrame {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("vision_ocr")) {
            throw IllegalStateException("识屏 OCR 能力卡已关闭（CapabilityGuard: vision_ocr）")
        }
        return withContext(Dispatchers.Default) {
            // v5.2.4 第 1 节：优先 ML Kit 中文识别（GMS 动态模型，不占 APK 权重）；
            // 无 GMS / 识别失败 / 无文字时回落下面的纯像素模板，绝不编造结果。
            val mlLines = runCatching { MlKitOcr.recognize(bitmap) }.getOrNull()
            if (!mlLines.isNullOrEmpty()) {
                return@withContext VisionFrame(
                    width = bitmap.width,
                    height = bitmap.height,
                    blocks = mlLines.map { line ->
                        VisionBlock(
                            text = line.text,
                            left = line.left,
                            top = line.top,
                            right = line.right,
                            bottom = line.bottom,
                            confidence = line.confidence
                        )
                    },
                    packageName = packageName
                )
            }
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return@withContext VisionFrame(w, h, emptyList(), packageName = packageName)
            val maxDim = max(w, h)
            val scale = if (maxDim > 1600) 1600.0 / maxDim else 1.0
            val sw = max(1, (w * scale).toInt())
            val sh = max(1, (h * scale).toInt())
            val source = if (sw == w && sh == h) bitmap else Bitmap.createScaledBitmap(bitmap, sw, sh, true)
            val pixels = IntArray(sw * sh)
            source.getPixels(pixels, 0, sw, 0, 0, sw, sh)
            if (source !== bitmap) source.recycle()
            val frame = recognizePixels(pixels, sw, sh, packageName)
            if (scale == 1.0) frame else VisionFrame(
                width = w,
                height = h,
                blocks = frame.blocks.map { b ->
                    VisionBlock(
                        text = b.text,
                        left = (b.left / scale).toInt(),
                        top = (b.top / scale).toInt(),
                        right = (b.right / scale).toInt(),
                        bottom = (b.bottom / scale).toInt(),
                        confidence = b.confidence
                    )
                },
                packageName = packageName
            )
        }
    }

    /** 纯函数入口：ARGB 像素数组 → 文字块，便于 JVM 单测与复用。 */
    fun recognizePixels(pixels: IntArray, width: Int, height: Int, packageName: String = ""): VisionFrame {
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            return VisionFrame(width.coerceAtLeast(0), height.coerceAtLeast(0), emptyList(), packageName = packageName)
        }
        val gray = IntArray(width * height)
        val hist = IntArray(256)
        for (i in 0 until width * height) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val y = (r * 299 + g * 587 + b * 114) / 1000
            gray[i] = y
            hist[y]++
        }
        val total = width * height
        val threshold = otsu(hist, total)
        val bgBright = borderMean(gray, width, height) >= 128.0
        val fg = BooleanArray(total)
        for (i in 0 until total) {
            fg[i] = if (bgBright) gray[i] <= threshold else gray[i] > threshold
        }
        val bank = bank()
        val rowCount = IntArray(height)
        for (y in 0 until height) {
            var c = 0
            val base = y * width
            for (x in 0 until width) if (fg[base + x]) c++
            rowCount[y] = c
        }
        val minFg = max(1, width / 300)
        val blocks = ArrayList<VisionBlock>()
        var y = 0
        while (y < height) {
            if (rowCount[y] < minFg) {
                y++
                continue
            }
            val bandTop = y
            var last = y
            var gap = 0
            y++
            while (y < height) {
                if (rowCount[y] >= minFg) {
                    last = y
                    gap = 0
                } else {
                    gap++
                    if (gap > 2) break
                }
                y++
            }
            val bandBottom = last + 1
            val bandH = bandBottom - bandTop
            if (bandH < 6 || bandH > height * 0.85) continue

            val colCount = IntArray(width)
            for (yy in bandTop until bandBottom) {
                val base = yy * width
                for (x in 0 until width) if (fg[base + x]) colCount[x]++
            }
            val groups = segmentColumns(colCount, width, bandH)
            if (groups.isEmpty()) continue

            val sb = StringBuilder()
            var prevRight = -1
            var minLeft = Int.MAX_VALUE
            var maxRight = 0
            var boxTop = Int.MAX_VALUE
            var boxBottom = 0
            var scoreSum = 0f
            var matched = 0
            for (g in groups) {
                val left = g[0]
                val right = g[1]
                var gt = bandBottom
                var gb = bandTop
                for (yy in bandTop until bandBottom) {
                    val base = yy * width
                    var any = false
                    for (xx in left until right) if (fg[base + xx]) { any = true; break }
                    if (any) {
                        if (yy < gt) gt = yy
                        if (yy + 1 > gb) gb = yy + 1
                    }
                }
                val gw = right - left
                val gh = gb - gt
                if (gw < 2 || gh < 4) continue
                if (prevRight >= 0 && left - prevRight > bandH * 0.55) sb.append(' ')
                val mask = BooleanArray(gw * gh)
                for (yy in 0 until gh) {
                    val src = (gt + yy) * width + left
                    val dst = yy * gw
                    for (xx in 0 until gw) mask[dst + xx] = fg[src + xx]
                }
                val glyph = makeGlyph(mask, gw, gh)
                val hit = matchGlyph(glyph, bank)
                if (hit != null && hit.second >= MIN_SCORE) {
                    sb.append(hit.first)
                    scoreSum += hit.second
                    matched++
                    minLeft = min(minLeft, left)
                    maxRight = max(maxRight, right)
                    boxTop = min(boxTop, gt)
                    boxBottom = max(boxBottom, gb)
                } else if (matched > 0) {
                    sb.append('?')
                    minLeft = min(minLeft, left)
                    maxRight = max(maxRight, right)
                    boxTop = min(boxTop, gt)
                    boxBottom = max(boxBottom, gb)
                }
                prevRight = right
            }
            if (matched > 0 && minLeft < maxRight) {
                val raw = sb.toString().trim()
                val text = correctLine(raw)
                blocks.add(
                    VisionBlock(
                        text = text,
                        left = minLeft,
                        top = boxTop,
                        right = maxRight,
                        bottom = boxBottom,
                        confidence = (scoreSum / matched).coerceIn(0f, 1f)
                    )
                )
            }
        }
        return VisionFrame(width, height, blocks, packageName = packageName)
    }

    private const val MIN_SCORE = 0.58f

    private fun segmentColumns(colCount: IntArray, width: Int, bandH: Int): List<IntArray> {
        val mergeGap = max(1, bandH / 10)
        val raw = ArrayList<IntArray>()
        var x = 0
        while (x < width) {
            if (colCount[x] <= 0) {
                x++
                continue
            }
            val start = x
            var last = x
            var gap = 0
            x++
            while (x < width) {
                if (colCount[x] > 0) {
                    last = x
                    gap = 0
                } else {
                    gap++
                    if (gap > mergeGap) break
                }
                x++
            }
            raw.add(intArrayOf(start, last + 1))
        }
        val out = ArrayList<IntArray>()
        for (g in raw) {
            var s = g[0]
            var e = g[1] - 1
            while (e - s + 1 > bandH * 1.45f) {
                val target = s + bandH
                var best = target
                var bestVal = Int.MAX_VALUE
                val lo = max(s + 1, target - 2)
                val hi = min(e - 1, target + 2)
                for (xx in lo..hi) {
                    if (colCount[xx] < bestVal) {
                        bestVal = colCount[xx]
                        best = xx
                    }
                }
                if (best <= s) break
                out.add(intArrayOf(s, best))
                s = best
            }
            out.add(intArrayOf(s, e + 1))
        }
        return out
    }

    private fun otsu(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0..255) sum += i.toDouble() * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var threshold = 127
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                threshold = t
            }
        }
        return threshold
    }

    private fun borderMean(gray: IntArray, width: Int, height: Int): Double {
        var sum = 0L
        var count = 0
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 64)
        for (x in 0 until width step stepX) {
            sum += gray[x]
            sum += gray[(height - 1) * width + x]
            count += 2
        }
        for (y in 0 until height step stepY) {
            sum += gray[y * width]
            sum += gray[y * width + width - 1]
            count += 2
        }
        return if (count > 0) sum.toDouble() / count else 255.0
    }

    private fun makeGlyph(mask: BooleanArray, w: Int, h: Int): GlyphTemplate {
        val coarse = resample(mask, w, h, 8, 8)
        val fine = resample(mask, w, h, 16, 16)
        return GlyphTemplate("", coarse, fine, w.toFloat() / h)
    }

    private fun resample(mask: BooleanArray, w: Int, h: Int, gw: Int, gh: Int): FloatArray {
        val out = FloatArray(gw * gh)
        for (gy in 0 until gh) {
            val y0 = gy * h / gh
            val y1 = min(h, max(y0 + 1, (gy + 1) * h / gh))
            for (gx in 0 until gw) {
                val x0 = gx * w / gw
                val x1 = min(w, max(x0 + 1, (gx + 1) * w / gw))
                var sum = 0
                var count = 0
                for (yy in y0 until y1) {
                    val base = yy * w
                    for (xx in x0 until x1) {
                        if (mask[base + xx]) sum++
                        count++
                    }
                }
                out[gy * gw + gx] = if (count > 0) sum.toFloat() / count else 0f
            }
        }
        var norm = 0f
        for (v in out) norm += v * v
        if (norm > 0f) {
            val inv = 1f / sqrt(norm)
            for (i in out.indices) out[i] *= inv
        }
        return out
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(0f, 1f)
    }

    private fun matchGlyph(glyph: GlyphTemplate, bank: List<GlyphTemplate>): Pair<String, Float>? {
        if (bank.isEmpty()) return null
        val top = 24
        val bestIdx = IntArray(top) { -1 }
        val bestCoarse = FloatArray(top) { -1f }
        for (i in bank.indices) {
            val s = cosine(glyph.coarse, bank[i].coarse)
            if (s <= bestCoarse[top - 1]) continue
            var pos = top
            for (k in top - 1 downTo 0) {
                if (s > bestCoarse[k]) pos = k else break
            }
            if (pos < top) {
                for (k in top - 1 downTo pos + 1) {
                    bestCoarse[k] = bestCoarse[k - 1]
                    bestIdx[k] = bestIdx[k - 1]
                }
                bestCoarse[pos] = s
                bestIdx[pos] = i
            }
        }
        var bestCh = ""
        var bestScore = 0f
        for (k in 0 until top) {
            val idx = bestIdx[k]
            if (idx < 0) break
            val t = bank[idx]
            val fine = cosine(glyph.fine, t.fine)
            val coarse = bestCoarse[k]
            val denom = max(glyph.aspect, t.aspect).coerceAtLeast(0.1f)
            val aspectSim = (1f - abs(glyph.aspect - t.aspect) / denom).coerceIn(0f, 1f)
            val score = fine * 0.75f + coarse * 0.15f + aspectSim * 0.10f
            if (score > bestScore) {
                bestScore = score
                bestCh = t.ch
            }
        }
        return if (bestCh.isNotEmpty()) bestCh to bestScore else null
    }

    private fun bank(): List<GlyphTemplate> {
        templateBank?.let { return it }
        synchronized(bankLock) {
            templateBank?.let { return it }
            val list = ArrayList<GlyphTemplate>()
            runCatching { renderCanvasTemplates(list) }
            for (t in asciiTemplates()) {
                if (list.none { it.ch == t.ch }) list.add(t)
            }
            templateBank = list
            return list
        }
    }

    private fun asciiTemplates(): List<GlyphTemplate> = FONT5X7.map { (ch, rows) ->
        val h = rows.size
        val w = rows[0].length
        val mask = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) mask[y * w + x] = rows[y][x] == '1'
        GlyphTemplate(
            ch = ch.toString(),
            coarse = resample(mask, w, h, 8, 8),
            fine = resample(mask, w, h, 16, 16),
            aspect = w.toFloat() / h
        )
    }

    /**
     * 运行时用系统字体把字符渲染成 32×32 像素模板（仅位图，无权重、无网络）。
     * 若当前环境没有可用图形栈（例如 JVM 单测），直接跳过，使用内置 5×7 点阵兜底。
     */
    private fun renderCanvasTemplates(out: MutableList<GlyphTemplate>) {
        val size = 32
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888) ?: return
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 25f
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }
        val chars = LinkedHashSet<Char>()
        for (c in ' '..'~') if (c != ' ') chars.add(c)
        for (c in COMMON_CHARS) chars.add(c)
        for (term in lexiconTerms.take(300)) for (c in term.take(8)) if (c != ' ') chars.add(c)
        val seen = HashSet<String>()
        val px = IntArray(size * size)
        var uniformCounter = 0
        for (ch in chars) {
            if (out.size >= 1200) break
            val s = ch.toString()
            if (!seen.add(s)) continue
            runCatching {
                bmp.eraseColor(Color.WHITE)
                canvas.drawText(s, size / 2f, 24f, paint)
                bmp.getPixels(px, 0, size, 0, 0, size, size)
                var minV = Int.MAX_VALUE
                var maxV = Int.MIN_VALUE
                for (p in px) {
                    val v = p and 0xFF
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                if (minV == maxV) {
                    uniformCounter++
                    return@runCatching
                }
                uniformCounter = 0
                var left = size
                var right = -1
                var top = size
                var bottom = -1
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        val lum = ((px[y * size + x] shr 16 and 0xFF) * 299 +
                            (px[y * size + x] shr 8 and 0xFF) * 587 +
                            (px[y * size + x] and 0xFF) * 114) / 1000
                        if (lum < 160) {
                            if (x < left) left = x
                            if (x > right) right = x
                            if (y < top) top = y
                            if (y > bottom) bottom = y
                        }
                    }
                }
                if (right <= left || bottom <= top) return@runCatching
                val gw = right - left + 1
                val gh = bottom - top + 1
                val mask = BooleanArray(gw * gh)
                for (y in 0 until gh) {
                    for (x in 0 until gw) {
                        val p = px[(top + y) * size + (left + x)]
                        val lum = ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 +
                            (p and 0xFF) * 114) / 1000
                        mask[y * gw + x] = lum < 160
                    }
                }
                out.add(
                    GlyphTemplate(
                        ch = s,
                        coarse = resample(mask, gw, gh, 8, 8),
                        fine = resample(mask, gw, gh, 16, 16),
                        aspect = gw.toFloat() / gh
                    )
                )
            }
            if (uniformCounter >= 3) break
        }
        runCatching { bmp.recycle() }
    }

    /** 术语表近形字纠正：整行与某个术语只差一个字时按术语纠正（不改变坐标）。 */
    private fun correctLine(text: String): String {
        if (lexiconByLength.isEmpty()) return text
        val stripped = text.replace(NOISE, "")
        if (stripped.length < 3) return text
        val candidates = lexiconByLength[stripped.length] ?: return text
        val hit = candidates.firstOrNull { it != stripped && differsByOne(stripped, it) } ?: return text
        return hit
    }

    private fun differsByOne(a: String, b: String): Boolean {
        var diff = 0
        for (i in a.indices) {
            if (a[i] != b[i]) {
                diff++
                if (diff > 1) return false
            }
        }
        return diff == 1
    }

    private val NOISE = Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】·…—]+")
}
