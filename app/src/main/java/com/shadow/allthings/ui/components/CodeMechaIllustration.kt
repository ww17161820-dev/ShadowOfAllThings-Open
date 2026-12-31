package com.shadow.allthings.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.shadow.allthings.ui.holo.HoloColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 5.1.0《万物之影》纯代码全身机甲（不加载任何静态图片 / 不读取位图资源）。
 *
 * 依据首页参考机甲图的视觉特征用 Canvas 矢量路径逐层绘制：
 *  - 左右两只独立的人形蓝光眼睛（不是横条目镜）；
 *  - 粗壮厚实的装甲头角（不是细天线）；
 *  - 宽肩甲、分层胸甲、可点击方舟反应堆核心、手臂拳套、腰甲、腿甲与落地机脚；
 *  - 背后悬浮水晶翼刃、远处星球与星野。
 *
 * 坐标系：以机甲本体高度 100 单位归一化，u = 机甲总高 / 100；x 以中线为 0。
 */
internal fun DrawScope.drawCodeMechaIllustration(
    phase: Float,
    visorPulse: Float,
    reactorColor: Color,
    spin: Float,
    councilOpen: Boolean,
    animate: Boolean,
    drift: Float
) {
    val w = size.width
    val h = size.height
    val cx = w / 2f
    val top = h * 0.02f + drift * 0.25f
    val bodyH = h * 0.96f
    val u = bodyH / 100f

    val obsidian = Color(0xFFF2F3F5)
    val darkSteel = Color(0xFFF2F3F5)
    val titanium = Color(0xFFF2F3F5)
    val gunmetal = Color(0xFF9BA1A9)
    val steel = Color(0xFF8AA6FF)
    val edgeBlue = Color(0xFF8AA6FF)
    val energy = Color(0xFF8AA6FF)
    val violet = Color(0xFF8AA6FF)
    val glowWhite = Color(0xFF1E2126)

    fun p(x: Float, y: Float) = Offset(cx + x * u, top + y * u)

    fun pathOf(points: List<Pair<Float, Float>>, mirror: Boolean = false): Path {
        val path = Path()
        points.forEachIndexed { index, (x, y) ->
            val px = cx + (if (mirror) -x else x) * u
            val py = top + y * u
            if (index == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        return path
    }

    fun poly(
        points: List<Pair<Float, Float>>,
        c1: Color,
        c2: Color,
        c3: Color = c2,
        edge: Color = edgeBlue.copy(alpha = 0.35f),
        edgeWidth: Float = 1.0f,
        mirror: Boolean = false
    ) {
        val minY = points.minOf { it.second }
        val maxY = points.maxOf { it.second }
        val path = pathOf(points, mirror)
        val brush = Brush.linearGradient(
            colors = listOf(c1, c2, c3),
            start = Offset(cx - 22f * u, top + minY * u),
            end = Offset(cx + 22f * u, top + maxY * u)
        )
        drawPath(path, brush)
        drawPath(path, edge, style = Stroke(width = edgeWidth * u * 0.08f + 0.6f))
    }

    fun sym(
        points: List<Pair<Float, Float>>,
        c1: Color,
        c2: Color,
        c3: Color = c2,
        edge: Color = edgeBlue.copy(alpha = 0.35f),
        edgeWidth: Float = 1.0f
    ) {
        poly(points, c1, c2, c3, edge, edgeWidth, mirror = false)
        poly(points, c1, c2, c3, edge, edgeWidth, mirror = true)
    }

    fun line(a: Pair<Float, Float>, b: Pair<Float, Float>, color: Color, width: Float = 1.1f) {
        drawLine(color, p(a.first, a.second), p(b.first, b.second), strokeWidth = width * u * 0.07f + 0.4f)
    }

    // ===== 1) 星野 / 远处星球 / 陨石（纯代码确定性生成，无随机库） =====
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF1E2126), Color(0xFF1E2126), Color.Transparent),
            center = Offset(cx + w * 0.30f, top + 18f * u),
            radius = 30f * u
        ),
        radius = 30f * u,
        center = Offset(cx + w * 0.30f, top + 18f * u)
    )
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color(0xFF1E2126), Color(0xFF1E2126), Color(0xFF1E2126)),
            center = Offset(cx + w * 0.30f, top + 18f * u),
            radius = 10.5f * u
        ),
        radius = 10.5f * u,
        center = Offset(cx + w * 0.30f, top + 18f * u)
    )
    for (i in 0 until 46) {
        val sx = cx + (sin(i * 12.9898f) * 0.5f) * w * 0.92f
        val sy = top + ((cos(i * 78.233f) * 0.5f + 0.5f) * 96f) * u
        val r = (0.35f + ((i * 7) % 5) * 0.16f) * u
        drawCircle(
            color = if (i % 4 == 0) energy.copy(alpha = 0.65f) else Color(0xFFF2F3F5).copy(alpha = 0.42f),
            radius = r,
            center = Offset(sx, sy)
        )
    }
    poly(
        listOf((38f to 70f), (43f to 66f), (45f to 70f), (42f to 74f), (39f to 73f)),
        Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), 0.7f
    )
    poly(
        listOf((-38f to 54f), (-34f to 50f), (-31f to 54f), (-34f to 58f)),
        Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), 0.7f
    )

    // ===== 2) 背后悬浮翼刃（左右各三枚，水晶金属质感） =====
    val wingEdge = edgeBlue.copy(alpha = 0.55f + 0.25f * visorPulse)
    sym(
        listOf((21f to 23f), (25f to 10f), (29f to 7f), (31f to 16f), (26f to 30f), (22f to 31f)),
        Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), wingEdge, 1.2f
    )
    sym(
        listOf((26f to 30f), (32f to 18f), (37f to 14f), (38f to 23f), (31f to 37f), (27f to 36f)),
        Color(0xFFF2F3F5), Color(0xFFF2F3F5), Color(0xFFF2F3F5), wingEdge, 1.1f
    )
    sym(
        listOf((19f to 30f), (21f to 23f), (23f to 30f), (21f to 39f)),
        Color(0xFFF2F3F5), Color(0xFF8AA6FF), Color(0xFFF2F3F5), wingEdge, 0.9f
    )
    sym(
        listOf((29f to 41f), (33f to 32f), (36f to 36f), (32f to 45f)),
        Color(0xFFF2F3F5), Color(0xFF8AA6FF), Color(0xFFF2F3F5), wingEdge, 0.8f
    )
    sym(
        listOf((30f to 9f), (33f to 4f), (34f to 12f), (32f to 19f)),
        Color(0xFF9BA1A9), Color(0xFF8AA6FF), Color(0xFFF2F3F5), edgeBlue.copy(alpha = 0.75f), 0.8f
    )

    // ===== 3) 双腿：大腿甲 / 膝甲 / 胫甲 / 厚实落地机脚 =====
    // 大腿
    sym(
        listOf((3f to 55f), (13f to 52f), (16f to 62f), (13f to 72f), (8f to 75f), (4f to 67f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.38f), 1.2f
    )
    sym(
        listOf((5f to 56f), (12f to 54f), (14f to 63f), (10f to 72f), (7f to 69f)),
        Color(0xFFF2F3F5), gunmetal, titanium, Color(0xFFF2F3F5), 0.7f
    )
    line((7f to 58f), (11f to 69f), energy.copy(alpha = 0.62f), 1.0f)
    // 膝甲（外凸尖角护膝）
    sym(
        listOf((4f to 70f), (12f to 68f), (16f to 74f), (13f to 82f), (6f to 83f), (2f to 77f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.55f), 1.2f
    )
    sym(
        listOf((8f to 64f), (11f to 68f), (13f to 75f), (9f to 77f), (7f to 70f)),
        Color(0xFF8AA6FF), steel, titanium, Color(0xFFF2F3F5), 0.8f
    )
    // 小腿 / 胫甲
    sym(
        listOf((4f to 81f), (13f to 80f), (15f to 88f), (12f to 94f), (5f to 95f), (2f to 89f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.42f), 1.2f
    )
    sym(
        listOf((6f to 82f), (11f to 82f), (12f to 89f), (9f to 93f), (5f to 92f)),
        Color(0xFFF2F3F5), gunmetal, titanium, Color(0xFFF2F3F5), 0.7f
    )
    line((8f to 83f), (8f to 92f), energy.copy(alpha = 0.55f), 0.9f)
    // 机脚（厚实落地，向外延伸）
    sym(
        listOf((3f to 93f), (13f to 92f), (17f to 96f), (18f to 99f), (2f to 99f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.55f), 1.2f
    )
    sym(
        listOf((5f to 94f), (12f to 93.5f), (15f to 96.5f), (6f to 96.5f)),
        Color(0xFF8AA6FF), steel, titanium, Color(0xFFF2F3F5), 0.7f
    )
    line((2f to 98.6f), (18f to 98.6f), energy.copy(alpha = 0.5f), 0.9f)

    // ===== 4) 腰甲 / 胯部装甲 =====
    poly(
        listOf((-8f to 49f), (0f to 47f), (8f to 49f), (11f to 58f), (5f to 64f), (0f to 61f), (-5f to 64f), (-11f to 58f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.45f), 1.2f
    )
    sym(
        listOf((9f to 50f), (16f to 55f), (14f to 62f), (8f to 59f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.42f), 1.0f
    )
    poly(
        listOf((-3f to 53f), (0f to 51f), (3f to 53f), (2f to 62f), (0f to 64f), (-2f to 62f)),
        gunmetal, steel, titanium, Color(0xFFF2F3F5), 0.8f
    )
    line((0f to 51f), (0f to 61f), energy.copy(alpha = 0.7f), 1.1f)

    // ===== 5) 躯干：宽胸甲 + 分层腹甲 =====
    poly(
        listOf((-15f to 17f), (0f to 15f), (15f to 17f), (22f to 24f), (19f to 37f), (11f to 45f), (0f to 49f), (-11f to 45f), (-19f to 37f), (-22f to 24f)),
        obsidian, darkSteel, obsidian, edgeBlue.copy(alpha = 0.35f), 1.2f
    )
    // 左右胸甲
    sym(
        listOf((2f to 18f), (16f to 16f), (22f to 23f), (19f to 34f), (10f to 37f), (4f to 30f)),
        titanium, gunmetal, Color(0xFFF2F3F5), Color(0xFFF2F3F5), 1.1f
    )
    sym(
        listOf((4f to 20f), (14f to 18f), (18f to 23f), (16f to 29f), (9f to 31f), (5f to 26f)),
        Color(0xFF8AA6FF), steel, titanium, Color(0xFFF2F3F5), 0.8f
    )
    // 胸甲斜向高光与胸口能量纹
    sym(
        listOf((6f to 31f), (16f to 29.5f), (17f to 32f), (7f to 34f)),
        energy.copy(alpha = 0.55f), energy.copy(alpha = 0.28f), energy.copy(alpha = 0.12f),
        energy.copy(alpha = 0.75f), 0.6f
    )
    // 腋下与肋部装甲
    sym(
        listOf((6f to 37f), (16f to 35.5f), (17f to 41f), (9f to 44f), (4f to 41f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.35f), 0.9f
    )
    // 腹甲四段
    for (i in 0 until 4) {
        val y0 = 39f + i * 3.0f
        poly(
            listOf((-6.5f to y0), (0f to y0 - 1.2f), (6.5f to y0), (5.5f to y0 + 2.6f), (0f to y0 + 3.6f), (-5.5f to y0 + 2.6f)),
            titanium, gunmetal, darkSteel, Color(0xFFF2F3F5), 0.7f
        )
    }
    line((0f to 37f), (0f to 49f), energy.copy(alpha = 0.45f), 0.8f)

    // ===== 6) 肩甲（厚重多层 + 向上尖刺） =====
    sym(
        listOf((15f to 13f), (25f to 8f), (33f to 14f), (36f to 25f), (30f to 32f), (20f to 28f), (16f to 22f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.62f), 1.4f
    )
    sym(
        listOf((19f to 13f), (26f to 9.5f), (32f to 15f), (33f to 23f), (28f to 27f), (21f to 23f)),
        Color(0xFF8AA6FF), steel, gunmetal, Color(0xFFF2F3F5), 0.9f
    )
    sym(
        listOf((24f to 8f), (28f to 1.5f), (30f to 4f), (31f to 15f), (26f to 13f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.65f), 1.0f
    )
    sym(
        listOf((30f to 28f), (34f to 24f), (37f to 28f), (34f to 35f), (30f to 34f)),
        gunmetal, steel, titanium, edgeBlue.copy(alpha = 0.48f), 0.9f
    )
    sym(
        listOf((22f to 25f), (29f to 24f), (30f to 27f), (23f to 28f)),
        energy.copy(alpha = 0.62f), energy.copy(alpha = 0.25f), energy.copy(alpha = 0.1f),
        energy.copy(alpha = 0.8f), 0.6f
    )

    // ===== 7) 手臂与拳套 =====
    sym(
        listOf((20f to 27f), (29f to 30f), (28f to 41f), (22f to 43f), (18f to 36f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.4f), 1.1f
    )
    sym(
        listOf((21f to 28f), (27f to 30.5f), (26.5f to 39f), (22f to 40f), (20f to 34f)),
        Color(0xFF8AA6FF), gunmetal, titanium, Color(0xFFF2F3F5), 0.7f
    )
    // 肘关节
    drawCircle(HoloColors.Obsidian, radius = 3.2f * u, center = p(24f, 43f))
    drawCircle(HoloColors.SteelLight.copy(alpha = 0.7f), radius = 3.2f * u, center = p(24f, 43f), style = Stroke(width = 0.9f * u * 0.08f + 0.5f))
    drawCircle(energy.copy(alpha = 0.55f), radius = 1.1f * u, center = p(24f, 43f))
    // 前臂粗壮拳套
    sym(
        listOf((21f to 43f), (30f to 42f), (33f to 51f), (29f to 58f), (22f to 57f), (19f to 50f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.5f), 1.2f
    )
    sym(
        listOf((22f to 44f), (29f to 43.5f), (31f to 50f), (27f to 54f), (22f to 53f)),
        Color(0xFF8AA6FF), steel, gunmetal, Color(0xFFF2F3F5), 0.8f
    )
    sym(
        listOf((23f to 53f), (29f to 54f), (30f to 59f), (26f to 61f), (22f to 59f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.45f), 1.0f
    )
    line((24f to 45f), (27f to 52f), energy.copy(alpha = 0.55f), 0.9f)
    sym(
        listOf((30f to 45f), (34f to 44f), (36f to 49f), (33f to 53f), (31f to 50f)),
        gunmetal, steel, titanium, edgeBlue.copy(alpha = 0.45f), 0.8f
    )

    // ===== 8) 颈部与领甲 =====
    poly(
        listOf((-4.5f to 10f), (4.5f to 10f), (5f to 17f), (-5f to 17f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.35f), 0.9f
    )
    sym(
        listOf((4f to 11f), (12f to 12f), (15f to 17f), (6f to 18f)),
        gunmetal, steel, titanium, edgeBlue.copy(alpha = 0.45f), 0.9f
    )

    // ===== 9) 头盔：两只独立人形眼睛 + 粗壮厚实装甲角 =====
    // 后脑与头盔主体
    poly(
        listOf((-7.5f to 4.5f), (0f to 1.5f), (7.5f to 4.5f), (9f to 10f), (7f to 14.5f), (0f to 16f), (-7f to 14.5f), (-9f to 10f)),
        obsidian, titanium, darkSteel, edgeBlue.copy(alpha = 0.6f), 1.1f
    )
    // 额头甲片
    poly(
        listOf((-5.5f to 4.5f), (0f to 2.5f), (5.5f to 4.5f), (5f to 8f), (0f to 6.8f), (-5f to 8f)),
        Color(0xFF8AA6FF), steel, gunmetal, Color(0xFFF2F3F5), 0.8f
    )
    // 眉骨护甲
    sym(
        listOf((0.8f to 7.2f), (7.2f to 6.2f), (8.2f to 8.1f), (1.2f to 8.7f)),
        gunmetal, steel, titanium, Color(0xFFF2F3F5), 0.7f
    )
    // 左右独立眼睛（斜向窄长人眼，不是横贯目镜）
    sym(
        listOf((1.6f to 8.8f), (6.8f to 7.6f), (6.3f to 9.5f), (2.1f to 10.2f)),
        Color(0xFFF2F3F5), glowWhite, energy, Color(0xFF1E2126), 0.5f
    )
    // 眼睛外层发光与高光瞳点
    for (side in listOf(-1f, 1f)) {
        val eye = p(side * 4.4f, 8.9f)
        val glowR = (5.2f + 1.6f * visorPulse) * u
        drawCircle(
            brush = Brush.radialGradient(
                listOf(energy.copy(alpha = 0.42f * visorPulse), violet.copy(alpha = 0.16f), Color.Transparent),
                center = eye,
                radius = glowR
            ),
            radius = glowR,
            center = eye
        )
        drawCircle(Color(0xFFF2F3F5).copy(alpha = 0.92f), radius = 0.95f * u, center = p(side * 4.5f, 8.9f))
    }
    // 鼻梁中脊
    poly(
        listOf((-0.9f to 8.2f), (0.9f to 8.2f), (1.2f to 12.4f), (-1.2f to 12.4f)),
        darkSteel, gunmetal, titanium, Color(0xFFF2F3F5), 0.6f
    )
    // 面罩与下颌装甲（左右分开的呼吸格栅）
    poly(
        listOf((-4.6f to 11.8f), (0f to 11.2f), (4.6f to 11.8f), (3f to 15.2f), (0f to 16.2f), (-3f to 15.2f)),
        darkSteel, titanium, obsidian, edgeBlue.copy(alpha = 0.38f), 0.8f
    )
    sym(
        listOf((1.2f to 12.8f), (3.8f to 12.6f), (3.2f to 14.6f), (1.0f to 14.9f)),
        gunmetal, steel, titanium, Color(0xFFF2F3F5), 0.5f
    )
    // 粗壮厚实装甲头角（宽基座、厚实立体，绝不是细天线）
    sym(
        listOf((4.2f to 6.4f), (8.8f to 1.8f), (15.2f to -0.8f), (13.4f to 4.8f), (8.6f to 9.2f), (5.2f to 9.0f)),
        titanium, gunmetal, darkSteel, edgeBlue.copy(alpha = 0.72f), 1.3f
    )
    sym(
        listOf((6.4f to 5.8f), (9.6f to 2.4f), (13.4f to 0.4f), (11.6f to 4.6f), (8.2f to 7.8f)),
        Color(0xFF8AA6FF), steel, gunmetal, Color(0xFFF2F3F5), 0.9f
    )
    // 头角根部加固甲环
    sym(
        listOf((4.0f to 6.2f), (6.4f to 5.4f), (6.8f to 8.6f), (4.8f to 9.2f)),
        gunmetal, steel, titanium, edgeBlue.copy(alpha = 0.55f), 0.7f
    )

    // ===== 10) 胸口方舟反应堆（与 DigitalLifeCore 同心） =====
    val reactor = p(0f, 30f)
    val rr = (5.6f * u).coerceAtLeast(8f)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(reactorColor.copy(alpha = 0.55f), reactorColor.copy(alpha = 0.18f), Color.Transparent),
            center = reactor,
            radius = rr * 3.3f
        ),
        radius = rr * 3.3f,
        center = reactor
    )
    drawCircle(obsidian, radius = rr * 1.18f, center = reactor)
    drawCircle(reactorColor.copy(alpha = 0.9f), radius = rr * 0.94f, center = reactor, style = Stroke(width = 2.4f * u * 0.08f + 0.7f))
    drawArc(
        color = if (councilOpen) HoloColors.Amber else HoloColors.Cyan,
        startAngle = spin, sweepAngle = if (councilOpen) 260f else 150f, useCenter = false,
        topLeft = Offset(reactor.x - rr * 1.36f, reactor.y - rr * 1.36f),
        size = androidx.compose.ui.geometry.Size(rr * 2.72f, rr * 2.72f),
        style = Stroke(width = 1.9f * u * 0.08f + 0.6f)
    )
    drawArc(
        color = HoloColors.Amber.copy(alpha = 0.9f),
        startAngle = -spin * 0.7f + 180f, sweepAngle = 90f, useCenter = false,
        topLeft = Offset(reactor.x - rr * 1.56f, reactor.y - rr * 1.56f),
        size = androidx.compose.ui.geometry.Size(rr * 3.12f, rr * 3.12f),
        style = Stroke(width = 1.25f * u * 0.08f + 0.4f)
    )
    // 反应堆向肩部与腹部的能量细线
    for (sx in listOf(-1f, 1f)) {
        val pulse = 0.22f + 0.36f * ((sin(phase * 2f * PI + sx).toFloat() + 1f) / 2f)
        drawLine(
            color = energy.copy(alpha = if (animate) pulse else 0.35f),
            start = reactor,
            end = p(sx * 16f, 33f),
            strokeWidth = 1.0f * u * 0.06f + 0.35f
        )
        drawLine(
            color = violet.copy(alpha = if (animate) pulse * 0.7f else 0.25f),
            start = reactor,
            end = p(sx * 5f, 44f),
            strokeWidth = 0.8f * u * 0.06f + 0.3f
        )
    }

    // ===== 11) 扫描微光与胸口下缘反光 =====
    if (animate) {
        val scanX = ((phase * 1.6f) % 1f) * w
        drawLine(
            color = edgeBlue.copy(alpha = 0.10f),
            start = Offset(scanX, 0f),
            end = Offset(scanX - w * 0.1f, h),
            strokeWidth = 2f
        )
    }
}
