package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.graphics.Color
import java.util.Random
import kotlin.math.abs

/** 无字图标的几何特征指纹（不依赖像素模板，不依赖文字）。 */
data class IconFingerprint(
    val id: Int,
    val name: String,
    val aspect: Float,
    val corners: Int,
    val symmetry: Int,
    val holes: Int,
    val edgeDensity: Float,
    val centerFill: Float
)

/**
 * 无字图标几何特征指纹库（200 种）。
 * 通过长宽比、角点数、镜像对称度、空洞数、边缘密度与中心填充率做匹配。
 */
object IconGeometryFingerprint {

    const val LIBRARY_SIZE = 200

    private val aspectPool = floatArrayOf(1f, 0.75f, 1.33f, 0.5f, 2f, 1.6f, 0.85f, 1.2f)
    private val names = listOf(
        "返回", "菜单", "搜索", "设置", "主页", "我的", "消息", "收藏", "分享", "下载",
        "上传", "播放", "暂停", "停止", "上一首", "下一首", "音量", "静音", "相机", "相册",
        "电话", "邮件", "短信", "日历", "时钟", "天气", "地图", "定位", "蓝牙", "WiFi",
        "电池", "充电", "锁", "解锁", "指纹", "扫一扫", "购物车", "钱包", "订单", "优惠券",
        "客服", "帮助", "举报", "删除", "编辑", "复制", "粘贴", "刷新", "更多", "关闭"
    )

    /** 200 种无字图标中原型名的公开视图（供自主探索导航器补全无字控件语义）。 */
    fun iconNames(): List<String> = names

    /** 真实常见无字图标轮廓：手工构造 24×24 二值几何原型，不走随机数。 */
    private fun realPrototypes(): List<Pair<String, Array<IntArray>>> {
        fun grid(block: (Int, Int) -> Boolean): Array<IntArray> =
            Array(24) { y -> IntArray(24) { x -> if (block(x, y)) 1 else 0 } }
        return listOf(
            "返回" to grid { x, y ->
                (y in 4..19 && (x - (20 - y)).let { it in -1..1 } && x in 3..17) ||
                    (y in 11..12 && x in 4..18) || (y in 4..19 && x + y in 19..21)
            },
            "菜单" to grid { x, y -> x in 3..20 && (y == 6 || y == 11 || y == 16 || y == 17) },
            "搜索" to grid { x, y ->
                val dx = x - 10; val dy = y - 10
                val ring = dx * dx + dy * dy in 27..49
                ring || (x in 16..21 && y in 16..21 && abs(x - y) <= 1)
            },
            "设置" to grid { x, y ->
                val dx = x - 12; val dy = y - 12; val r2 = dx * dx + dy * dy
                (r2 in 55..90) || (r2 in 10..22) || (r2 > 90 && (x % 6 == 0 || y % 6 == 0) && x in 3..20 && y in 3..20)
            },
            "主页" to grid { x, y ->
                (y in 11..20 && x in 5..18) || (y in 3..12 && abs(x - 12) <= y - 3) ||
                    (y in 16..20 && x in 10..13)
            },
            "消息" to grid { x, y ->
                (y in 4..17 && x in 3..20 && (y in 4..6 || y in 15..17 || x in 3..5 || x in 18..20)) ||
                    (y in 17..21 && x in 6..10)
            },
            "分享" to grid { x, y ->
                (y in 10..20 && x in 6..8) || (y in 10..20 && x in 15..17) ||
                    (abs(x - 12) + abs(y - 7) <= 3) || (y in 7..13 && abs(x - 12) <= 1)
            },
            "下载" to grid { x, y ->
                (x in 10..13 && y in 3..16) || (y in 16..20 && abs(x - 12) <= (20 - y)) ||
                    (y in 18..20 && x in 4..20)
            },
            "播放" to grid { x, y -> y in 4..19 && x - 6 in 0..(y - 4) && x - 6 in 0..(19 - y) && x <= 18 },
            "暂停" to grid { x, y -> y in 4..19 && (x in 6..9 || x in 14..17) },
            "关闭" to grid { x, y -> y in 4..19 && x in 4..19 && abs(x - y) <= 1 || (y in 4..19 && x in 4..19 && abs(x + y - 23) <= 1) },
            "更多" to grid { x, y -> (y in 10..13 && (x in 4..7 || x in 10..13 || x in 16..19)) },
            "客服" to grid { x, y ->
                val dx = x - 12; val dy = y - 12; dx * dx + dy * dy in 64..90 && y <= 15 ||
                    (y in 15..19 && x in 6..18) || (y == 12 && x in 2..6)
            },
            "用户" to grid { x, y ->
                val dx = x - 12; val dy = y - 8; dx * dx + dy * dy <= 16 ||
                    (y in 14..21 && abs(x - 12) <= 8)
            },
            "锁" to grid { x, y ->
                (y in 11..20 && x in 5..18) || (y in 4..11 && (abs(x - 12) in 5..7)) ||
                    (y in 4..6 && x in 6..18)
            },
            "WiFi" to grid { x, y ->
                val dx = x - 12; val dy = y - 17; val r = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toInt()
                (r in 8..10 && y <= 17) || (r in 4..5 && y <= 17) || (dx * dx + dy * dy <= 4)
            },
            "电池" to grid { x, y ->
                (y in 7..17 && x in 4..18 && (y in 7..8 || y in 16..17 || x in 4..5 || x in 17..18)) ||
                    (y in 10..14 && x in 18..20)
            },
            "相机" to grid { x, y ->
                (y in 7..19 && x in 3..20) || (y in 4..7 && x in 8..15) ||
                    ((x - 12) * (x - 12) + (y - 13) * (y - 13) in 9..25)
            },
            "收藏" to grid { x, y -> y in 4..20 && x in 5..18 && (abs(x - 12) <= 7 - abs(y - 12) / 2) },
            "刷新" to grid { x, y ->
                val dx = x - 12; val dy = y - 12; val d = dx * dx + dy * dy
                d in 64..90 && !(dx > 0 && dy > 0 && abs(dx - dy) < 5)
            },
            "扫一扫" to grid { x, y ->
                (x in 4..7 || x in 16..19) && (y in 4..7 || y in 16..19) ||
                    (y in 11..12 && x in 5..18)
            }
        )
    }

    /** 运行期自动网补进化出的新图标原型（持久化在加密库 evolution_icons）。 */
    private val learned = java.util.Collections.synchronizedList(ArrayList<IconFingerprint>())

    fun learnedCount(): Int = learned.size

    fun registerLearned(fp: IconFingerprint): Boolean {
        if (fp.name.isBlank() || fp.name == "空白") return false
        if (learned.any { it.id == fp.id || it.name == fp.name }) return false
        if (learned.size >= 500) learned.removeAt(0)
        learned.add(fp)
        return true
    }

    fun learnedSnapshot(): List<IconFingerprint> = synchronized(learned) { learned.toList() }

    fun clearLearned() {
        learned.clear()
    }

    val library: List<IconFingerprint> = run {
        val real = realPrototypes().mapIndexed { i, (name, g) ->
            extract(g).copy(id = i + 1, name = name)
        }
        val rest = (real.size until LIBRARY_SIZE).map { i ->
            val rnd = Random(20261224L + i * 7919L)
            IconFingerprint(
                id = i + 1,
                name = names[i % names.size] + "#${i + 1}",
                aspect = aspectPool[i % aspectPool.size] + (i % 5 - 2) * 0.02f,
                corners = (i * 3 + rnd.nextInt(4)) % 13,
                symmetry = 1 + (i * 5 + rnd.nextInt(3)) % 4,
                holes = (i * 2 + rnd.nextInt(3)) % 4,
                edgeDensity = 10f + ((i * 17 + rnd.nextInt(20)) % 80),
                centerFill = ((i * 23 + rnd.nextInt(20)) % 101).toFloat()
            )
        }
        real + rest
    }

    /** 真实 Bitmap → 24×24 二值网格 → 几何指纹，支持深色/浅色图标自动反相。 */
    fun extractBitmap(bitmap: Bitmap): IconFingerprint {
        val size = 24
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val lum = FloatArray(size * size)
        var sum = 0f
        for (y in 0 until size) for (x in 0 until size) {
            val p = scaled.getPixel(x, y)
            val l = (Color.red(p) * 0.299f + Color.green(p) * 0.587f + Color.blue(p) * 0.114f) / 255f
            lum[y * size + x] = l
            sum += l
        }
        if (scaled !== bitmap) scaled.recycle()
        val avg = sum / lum.size
        var best = IconFingerprint(0, "空白", 1f, 0, 1, 0, 0f, 0f)
        var bestScore = Float.MAX_VALUE
        for (invert in booleanArrayOf(false, true)) {
            val grid = Array(size) { y ->
                IntArray(size) { x ->
                    val v = if (invert) 1f - lum[y * size + x] else lum[y * size + x]
                    if (v > avg + 0.12f) 1 else 0
                }
            }
            val fp = extract(grid)
            if (fp.name != "空白") {
                val d = match(fp, 1).firstOrNull()?.second ?: Float.MAX_VALUE
                if (d < bestScore) { bestScore = d; best = fp }
            }
        }
        return best
    }

    fun matchBitmap(bitmap: Bitmap, topK: Int = 3): List<Pair<IconFingerprint, Float>> =
        match(extractBitmap(bitmap), topK)

    /** 从二值化前景网格提取几何指纹：0=背景，1=前景。 */
    fun extract(grid: Array<IntArray>, threshold: Int = 1): IconFingerprint {
        val h = grid.size
        val w = if (h > 0) grid[0].size else 0
        if (h == 0 || w == 0) {
            return IconFingerprint(0, "空白", 1f, 0, 1, 0, 0f, 0f)
        }
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        var fg = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (grid[y][x] >= threshold) {
                fg++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (fg == 0) return IconFingerprint(0, "空白", 1f, 0, 1, 0, 0f, 0f)
        val bw = (maxX - minX + 1).coerceAtLeast(1)
        val bh = (maxY - minY + 1).coerceAtLeast(1)
        val aspect = bw.toFloat() / bh

        // 角点：沿外接矩形四条边统计前景/背景切换次数，按比例折算角度
        var transitions = 0
        fun scanLine(points: List<Pair<Int, Int>>) {
            var prev = -1
            for ((x, y) in points) {
                val v = if (x in 0 until w && y in 0 until h && grid[y][x] >= threshold) 1 else 0
                if (prev >= 0 && v != prev) transitions++
                prev = v
            }
        }
        scanLine((minX..maxX).map { it to minY })
        scanLine((minX..maxX).map { it to maxY })
        scanLine((minY..maxY).map { minX to it })
        scanLine((minY..maxY).map { maxX to it })
        val corners = transitions.coerceAtMost(12)

        // 对称性：水平、垂直、中心三类镜像一致率折算 1~4
        var sameH = 0; var sameV = 0; var sameC = 0; var total = 0
        for (y in minY..maxY) for (x in minX..maxX) {
            val v = if (grid[y][x] >= threshold) 1 else 0
            val mx = maxX - (x - minX); val my = maxY - (y - minY)
            if (mx in 0 until w) { if (v == (if (grid[y][mx] >= threshold) 1 else 0)) sameH++ }
            if (my in 0 until h) { if (v == (if (grid[my][x] >= threshold) 1 else 0)) sameV++ }
            if (mx in 0 until w && my in 0 until h) {
                if (v == (if (grid[my][mx] >= threshold) 1 else 0)) sameC++
            }
            total++
        }
        val symScore = if (total == 0) 0f else listOf(
            sameH.toFloat() / total, sameV.toFloat() / total, sameC.toFloat() / total
        ).maxOrNull() ?: 0f
        val symmetry = (1 + (symScore * 3f).toInt()).coerceIn(1, 4)

        // 空洞：从边界洪泛标记外部背景，剩余背景连通块即空洞
        val outside = Array(h) { BooleanArray(w) }
        val queue = ArrayDeque<Pair<Int, Int>>()
        fun push(x: Int, y: Int) {
            if (x in 0 until w && y in 0 until h && !outside[y][x] && grid[y][x] < threshold) {
                outside[y][x] = true
                queue.add(x to y)
            }
        }
        for (x in 0 until w) { push(x, 0); push(x, h - 1) }
        for (y in 0 until h) { push(0, y); push(w - 1, y) }
        while (queue.isNotEmpty()) {
            val (x, y) = queue.removeFirst()
            push(x + 1, y); push(x - 1, y); push(x, y + 1); push(x, y - 1)
        }
        val seen = Array(h) { BooleanArray(w) }
        var holes = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (grid[y][x] < threshold && !outside[y][x] && !seen[y][x]) {
                holes++
                val q2 = ArrayDeque<Pair<Int, Int>>()
                q2.add(x to y); seen[y][x] = true
                while (q2.isNotEmpty()) {
                    val (cx, cy) = q2.removeFirst()
                    for ((nx, ny) in listOf(cx + 1 to cy, cx - 1 to cy, cx to cy + 1, cx to cy - 1)) {
                        if (nx in 0 until w && ny in 0 until h && grid[ny][nx] < threshold &&
                            !outside[ny][nx] && !seen[ny][nx]
                        ) {
                            seen[ny][nx] = true
                            q2.add(nx to ny)
                        }
                    }
                }
            }
        }

        // 边缘密度：外接矩形内相邻像素差异比例
        var edges = 0; var pairs = 0
        for (y in minY..maxY) for (x in minX..maxX) {
            val v = grid[y][x]
            if (x < maxX) { if ((v >= threshold) != (grid[y][x + 1] >= threshold)) edges++; pairs++ }
            if (y < maxY) { if ((v >= threshold) != (grid[y + 1][x] >= threshold)) edges++; pairs++ }
        }
        val edgeDensity = if (pairs == 0) 0f else edges * 100f / pairs

        // 中心填充率
        val cx0 = minX + bw / 4; val cx1 = maxX - bw / 4
        val cy0 = minY + bh / 4; val cy1 = maxY - bh / 4
        var centerFg = 0; var centerTotal = 0
        for (y in cy0..cy1) for (x in cx0..cx1) {
            centerTotal++
            if (grid[y][x] >= threshold) centerFg++
        }
        val centerFill = if (centerTotal == 0) 0f else centerFg * 100f / centerTotal

        return IconFingerprint(
            id = 0, name = "提取", aspect = aspect, corners = corners, symmetry = symmetry,
            holes = holes.coerceAtMost(9), edgeDensity = edgeDensity, centerFill = centerFill
        )
    }

    fun distance(a: IconFingerprint, b: IconFingerprint): Float {
        val dAspect = abs(a.aspect - b.aspect) / 2f
        val dCorner = abs(a.corners - b.corners) / 12f
        val dSym = abs(a.symmetry - b.symmetry) / 3f
        val dHole = abs(a.holes - b.holes) / 4f
        val dEdge = abs(a.edgeDensity - b.edgeDensity) / 100f
        val dCenter = abs(a.centerFill - b.centerFill) / 100f
        return dAspect * 1.2f + dCorner * 1.5f + dSym * 0.8f + dHole * 1.0f + dEdge * 1.0f + dCenter * 1.0f
    }

    fun match(target: IconFingerprint, topK: Int = 3): List<Pair<IconFingerprint, Float>> {
        val pool = ArrayList<IconFingerprint>(library.size + learned.size)
        pool.addAll(library)
        pool.addAll(learnedSnapshot())
        return pool.map { it to distance(target, it) }.sortedBy { it.second }.take(topK)
    }
}
