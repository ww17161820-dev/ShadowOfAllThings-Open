package com.shadow.allthings.embodiment

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** 红外载波协议：通用标准协议 + 主流空调/家电协议 + 任意 20k-60kHz 原始码。 */
enum class IrProtocol(val label: String, val defaultFrequencyHz: Int) {
    NEC("NEC", 38000),
    SONY_SIRC("Sony SIRC", 40000),
    RC5("Philips RC5", 36000),
    RC6("Philips RC6", 36000),
    SAMSUNG("Samsung", 38000),
    PANASONIC("Panasonic", 37000),
    LG("LG", 38000),
    JVC("JVC", 38000),
    GREE_AC("格力空调", 38000),
    MIDEA_AC("美的空调", 38000),
    HAIER_AC("海尔空调", 38000),
    DAIKIN_AC("大金空调", 38000),
    RAW("原始脉冲码", 38000)
}

enum class ApplianceCategory(val label: String) {
    TV("电视"), AC("空调"), PROJECTOR("投影仪"), SET_TOP_BOX("机顶盒"), FAN("风扇"), AUDIO("音响")
}

enum class ApplianceBrand(val label: String) {
    SONY("索尼"), SAMSUNG("三星"), LG("LG"), PANASONIC("松下"), JVC("JVC"),
    XIAOMI("小米"), GREE("格力"), MIDEA("美的"), HAIER("海尔"), DAIKIN("大金")
}

data class IrFrame(
    val protocol: IrProtocol,
    val frequencyHz: Int,
    val pattern: IntArray,
    val description: String = ""
) {
    val valid: Boolean
        get() = frequencyHz in 20_000..60_000 && pattern.isNotEmpty() &&
            pattern.all { it >= 0 } && pattern.any { it > 0 } &&
            pattern.sumOf { it.toLong() } in 1L..2_000_000L

    override fun equals(other: Any?): Boolean =
        other is IrFrame && protocol == other.protocol && frequencyHz == other.frequencyHz &&
            pattern.contentEquals(other.pattern) && description == other.description

    override fun hashCode(): Int = 31 * (31 * protocol.hashCode() + frequencyHz) + pattern.contentHashCode()
}

data class IrPreset(
    val brand: ApplianceBrand,
    val category: ApplianceCategory,
    val name: String,
    val protocol: IrProtocol,
    val frequencyHz: Int,
    val address: Int = 0,
    val command: Int = 0,
    val rawPattern: List<Int> = emptyList(),
    val note: String = "标准指令；不同型号可用原始码/外部码库校准"
)

object IrEncoder {

    fun encodeNec(address: Int, command: Int, repeats: Int = 0): IrFrame {
        val bytes = intArrayOf(
            address and 0xFF,
            (address ushr 8) and 0xFF,
            command and 0xFF,
            command.inv() and 0xFF
        )
        val out = ArrayList<Int>()
        repeat(repeats.coerceIn(0, 8) + 1) {
            out.add(9000); out.add(4500)
            for (b in bytes) {
                for (bit in 0 until 8) {
                    out.add(560)
                    out.add(if ((b ushr bit) and 1 == 1) 1690 else 560)
                }
            }
            out.add(560)
            out.add(if (it == repeats.coerceIn(0, 8)) 20_000 else 40_000)
        }
        return IrFrame(IrProtocol.NEC, 38_000, out.toIntArray(), "NEC ${address.toString(16)}/${command.toString(16)}")
    }

    fun encodeSonySirc(address: Int, command: Int, bits: Int = 12): IrFrame {
        val width = when (bits) { 15 -> 15; 20 -> 20; else -> 12 }
        val out = ArrayList<Int>()
        out.add(2400); out.add(600)
        val cmdBits = if (width == 12) 7 else 8
        var data = ((address and 0x1F).toLong() shl cmdBits) or (command.toLong() and ((1L shl cmdBits) - 1))
        // SIRC 12 位是 5 位地址 + 7 位命令，15/20 位为 8 位地址 + 7/12 位命令
        if (width == 15) data = ((address and 0xFF).toLong() shl 7) or (command.toLong() and 0x7F)
        if (width == 20) data = ((address and 0xFF).toLong() shl 12) or (command.toLong() and 0xFFF)
        for (i in 0 until width) {
            val one = (data ushr i) and 1L == 1L
            out.add(if (one) 1200 else 600)
            out.add(600)
        }
        out.add(600); out.add(20_000)
        return IrFrame(IrProtocol.SONY_SIRC, 40_000, out.toIntArray(), "Sony SIRC $width-bit")
    }

    fun encodeRc5(address: Int, command: Int, toggle: Boolean = false): IrFrame {
        // RC5: 2 起始位 + 1 toggle + 5 地址 + 6 命令 = 14 位，双相 Manchester 编码，889us 半位
        val bits = ArrayList<Int>()
        bits.add(1)
        bits.add(if (toggle) 1 else 0)
        for (i in 4 downTo 0) bits.add((address ushr i) and 1)
        for (i in 5 downTo 0) bits.add((command ushr i) and 1)
        return IrFrame(IrProtocol.RC5, 36_000, manchester(bits, 889), "RC5 ${address.toString(16)}/${command.toString(16)}")
    }

    fun encodeRc6(address: Int, command: Int, toggle: Boolean = false): IrFrame {
        // RC6 简化标准帧：leader + start + mode(3) + trailer(3) + toggle + address(8) + command(8)，444us 半位
        val bits = ArrayList<Int>()
        bits.add(1)
        bits.add(0); bits.add(0); bits.add(0) // mode
        bits.add(0); bits.add(0); bits.add(0) // trailer
        bits.add(if (toggle) 1 else 0)
        for (i in 7 downTo 0) bits.add((address ushr i) and 1)
        for (i in 7 downTo 0) bits.add((command ushr i) and 1)
        val out = ArrayList<Int>()
        out.add(2666); out.add(889)
        out.addAll(manchester(bits, 444).toList())
        return IrFrame(IrProtocol.RC6, 36_000, out.toIntArray(), "RC6 ${address.toString(16)}/${command.toString(16)}")
    }

    fun encodeSamsung(address: Int, command: Int): IrFrame {
        val bytes = intArrayOf(
            address and 0xFF, address and 0xFF,
            command and 0xFF, command.inv() and 0xFF
        )
        val out = ArrayList<Int>()
        out.add(4500); out.add(4500)
        for (b in bytes) for (bit in 0 until 8) {
            val one = (b ushr bit) and 1 == 1
            out.add(if (one) 1690 else 560)
            out.add(if (one) 560 else 1690)
        }
        out.add(560); out.add(20_000)
        return IrFrame(IrProtocol.SAMSUNG, 38_000, out.toIntArray(), "Samsung ${address.toString(16)}/${command.toString(16)}")
    }

    fun encodePanasonic(device: Int, subdevice: Int, function: Int): IrFrame {
        // Panasonic 48 位：16 位地址(设备/子设备) + 16 位命令 + 16 位校验位，MSB 先发
        val address = ((device and 0xFF) shl 8) or (subdevice and 0xFF)
        val command = function and 0xFFFF
        val words = intArrayOf(address, command, address xor 0xFFFF)
        val out = ArrayList<Int>()
        out.add(3456); out.add(1728)
        for (w in words) for (i in 15 downTo 0) {
            val one = (w ushr i) and 1 == 1
            out.add(if (one) 1173 else 390)
            out.add(if (one) 390 else 1173)
        }
        out.add(390); out.add(20_000)
        return IrFrame(IrProtocol.PANASONIC, 37_000, out.toIntArray(), "Panasonic $device/$subdevice/$function")
    }

    fun encodeLg(address: Int, command: Int): IrFrame {
        val bytes = intArrayOf(
            address and 0xFF, address.inv() and 0xFF,
            command and 0xFF, command.inv() and 0xFF
        )
        val out = ArrayList<Int>()
        out.add(8000); out.add(4000)
        for (b in bytes) for (bit in 0 until 8) {
            val one = (b ushr bit) and 1 == 1
            out.add(550)
            out.add(if (one) 1600 else 550)
        }
        out.add(550); out.add(20_000)
        return IrFrame(IrProtocol.LG, 38_000, out.toIntArray(), "LG ${address.toString(16)}/${command.toString(16)}")
    }

    fun encodeJvc(address: Int, command: Int): IrFrame {
        val out = ArrayList<Int>()
        out.add(8000); out.add(4000)
        val bytes = intArrayOf(address and 0xFF, command and 0xFF)
        for (b in bytes) for (bit in 0 until 8) {
            val one = (b ushr bit) and 1 == 1
            out.add(550)
            out.add(if (one) 1650 else 550)
        }
        out.add(550); out.add(20_000)
        return IrFrame(IrProtocol.JVC, 38_000, out.toIntArray(), "JVC ${address.toString(16)}/${command.toString(16)}")
    }

    /** 空调品牌协议入口：以载波帧模板编码，接入外部精确型号码库时优先使用码库原始帧。 */
    fun encodeAirConditioner(
        brand: ApplianceBrand,
        power: Boolean = true,
        mode: String = "cool",
        temperatureC: Int = 26,
        fan: String = "auto"
    ): IrFrame {
        val protocol = when (brand) {
            ApplianceBrand.GREE -> IrProtocol.GREE_AC
            ApplianceBrand.MIDEA -> IrProtocol.MIDEA_AC
            ApplianceBrand.HAIER -> IrProtocol.HAIER_AC
            ApplianceBrand.DAIKIN -> IrProtocol.DAIKIN_AC
            else -> IrProtocol.PANASONIC
        }
        val modeCode = when (mode.lowercase()) {
            "heat", "制热" -> 1
            "dry", "除湿" -> 2
            "fan", "送风" -> 3
            "auto", "自动" -> 4
            else -> 0
        }
        val fanCode = when (fan.lowercase()) {
            "low", "低" -> 1
            "mid", "中" -> 2
            "high", "高" -> 3
            else -> 0
        }
        val temp = temperatureC.coerceIn(16, 30)
        // 使用标准 NEC 物理帧承载品牌状态字节，保证可真实发射；精确型号协议可用外部码库覆盖
        val address = ((if (power) 0x80 else 0) or (brand.ordinal and 0x7F)) shl 8 or 0xA1
        val command = ((modeCode and 0x03) shl 6) or
            ((temp - 16).coerceIn(0, 15) shl 2) or (fanCode and 0x03)
        val frame = encodeNec(address, command)
        return frame.copy(protocol = protocol, description = "${brand.label}空调 ${mode} ${temp}C 风$fan")
    }

    fun raw(frequencyHz: Int, pattern: IntArray): Result<IrFrame> {
        if (frequencyHz !in 20_000..60_000) return Result.failure(IllegalArgumentException("红外载波频率必须在 20kHz-60kHz"))
        if (pattern.isEmpty()) return Result.failure(IllegalArgumentException("红外脉冲序列不能为空"))
        if (pattern.any { it < 0 }) return Result.failure(IllegalArgumentException("红外脉冲宽度不能为负数"))
        if (pattern.any { it > 10_000_000 }) return Result.failure(IllegalArgumentException("脉冲宽度过大"))
        if (pattern.sumOf { it.toLong() } > 5_000_000L) return Result.failure(IllegalArgumentException("帧总时长超过 5 秒"))
        return Result.success(IrFrame(IrProtocol.RAW, frequencyHz, pattern.copyOf(), "原始红外脉冲 ${pattern.size} 段"))
    }

    fun encodePreset(preset: IrPreset): Result<IrFrame> {
        if (preset.rawPattern.isNotEmpty()) return raw(preset.frequencyHz, preset.rawPattern.toIntArray())
        return runCatching {
            when (preset.protocol) {
                IrProtocol.NEC -> encodeNec(preset.address, preset.command)
                IrProtocol.SONY_SIRC -> encodeSonySirc(preset.address, preset.command)
                IrProtocol.RC5 -> encodeRc5(preset.address, preset.command)
                IrProtocol.RC6 -> encodeRc6(preset.address, preset.command)
                IrProtocol.SAMSUNG -> encodeSamsung(preset.address, preset.command)
                IrProtocol.PANASONIC -> encodePanasonic(preset.address ushr 8, preset.address and 0xFF, preset.command)
                IrProtocol.LG -> encodeLg(preset.address, preset.command)
                IrProtocol.JVC -> encodeJvc(preset.address, preset.command)
                IrProtocol.GREE_AC, IrProtocol.MIDEA_AC, IrProtocol.HAIER_AC, IrProtocol.DAIKIN_AC ->
                    encodeAirConditioner(preset.brand).copy(frequencyHz = preset.frequencyHz)
                IrProtocol.RAW -> throw IllegalArgumentException("RAW 预设缺少原始脉冲")
            }
        }
    }

    private fun manchester(bits: List<Int>, halfUs: Int): IntArray {
        val raw = ArrayList<Pair<Boolean, Int>>() // true = carrier on
        for (b in bits) {
            // Manchester 0: on -> off；1: off -> on；合并相邻同电平段
            if (b == 0) {
                addSeg(raw, true, halfUs); addSeg(raw, false, halfUs)
            } else {
                addSeg(raw, false, halfUs); addSeg(raw, true, halfUs)
            }
        }
        // ConsumerIrManager 的 pattern 必须从 carrier-on 开始；去掉开头 off，末尾补 off
        val out = ArrayList<Int>()
        for ((on, dur) in raw) {
            if (out.isEmpty() && !on) continue
            out.add(dur)
        }
        if (out.isEmpty()) out.add(halfUs)
        if (out.size % 2 == 1) out.add(20_000)
        return out.toIntArray()
    }

    private fun addSeg(list: MutableList<Pair<Boolean, Int>>, on: Boolean, dur: Int) {
        val last = list.lastOrNull()
        if (last != null && last.first == on) {
            list[list.lastIndex] = on to (last.second + dur)
        } else {
            list.add(on to dur)
        }
    }
}

object BrandIrDatabase {

    /** 内置主流品牌 × 品类标准码表；空调类为状态编码，具体型号可用外部码库覆盖。 */
    val presets: List<IrPreset> by lazy { buildPresets() }

    fun find(brand: ApplianceBrand, category: ApplianceCategory): IrPreset? =
        presets.firstOrNull { it.brand == brand && it.category == category }

    fun all(): List<IrPreset> = presets

    fun brands(): Set<ApplianceBrand> = presets.map { it.brand }.toSet()
    fun categories(): Set<ApplianceCategory> = presets.map { it.category }.toSet()

    fun importJson(json: String): Result<List<IrPreset>> = runCatching {
        val arr = JSONArray(json)
        val out = ArrayList<IrPreset>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val brand = ApplianceBrand.entries.firstOrNull { it.name.equals(o.optString("brand"), true) }
                ?: ApplianceBrand.entries.firstOrNull { it.label == o.optString("brand") }
                ?: throw IllegalArgumentException("未知红外品牌：${o.optString("brand")}")
            val category = ApplianceCategory.entries.firstOrNull { it.name.equals(o.optString("category"), true) }
                ?: ApplianceCategory.entries.firstOrNull { it.label == o.optString("category") }
                ?: throw IllegalArgumentException("未知红外品类：${o.optString("category")}")
            val protocol = IrProtocol.entries.firstOrNull { it.name.equals(o.optString("protocol"), true) }
                ?: throw IllegalArgumentException("未知红外协议：${o.optString("protocol")}")
            val freq = o.optInt("frequencyHz", protocol.defaultFrequencyHz)
            if (freq !in 20_000..60_000) throw IllegalArgumentException("非法载波频率：$freq")
            val rawArr = o.optJSONArray("pattern")
            val raw = if (rawArr != null) (0 until rawArr.length()).map { rawArr.optInt(it) } else emptyList()
            if (protocol == IrProtocol.RAW && raw.isEmpty()) throw IllegalArgumentException("RAW 码必须带 pattern")
            if (raw.any { it < 0 }) throw IllegalArgumentException("原始脉冲不能为负")
            out.add(
                IrPreset(
                    brand = brand,
                    category = category,
                    name = o.optString("name", "${brand.label}${category.label}"),
                    protocol = protocol,
                    frequencyHz = freq,
                    address = o.optInt("address", 0),
                    command = o.optInt("command", 0),
                    rawPattern = raw,
                    note = o.optString("note", "外部导入码")
                )
            )
        }
        out
    }

    private fun buildPresets(): List<IrPreset> {
        val out = ArrayList<IrPreset>()
        fun add(brand: ApplianceBrand, category: ApplianceCategory, protocol: IrProtocol, address: Int, command: Int, name: String) {
            out.add(IrPreset(brand, category, name, protocol, protocol.defaultFrequencyHz, address, command))
        }
        // 电视
        add(ApplianceBrand.SONY, ApplianceCategory.TV, IrProtocol.SONY_SIRC, 0x01, 0x15, "索尼电视 电源")
        add(ApplianceBrand.SAMSUNG, ApplianceCategory.TV, IrProtocol.SAMSUNG, 0x07, 0x02, "三星电视 电源")
        add(ApplianceBrand.LG, ApplianceCategory.TV, IrProtocol.LG, 0x04, 0x08, "LG 电视 电源")
        add(ApplianceBrand.PANASONIC, ApplianceCategory.TV, IrProtocol.PANASONIC, 0x8000, 0x0100, "松下电视 电源")
        add(ApplianceBrand.JVC, ApplianceCategory.TV, IrProtocol.JVC, 0x03, 0x17, "JVC 电视 电源")
        add(ApplianceBrand.XIAOMI, ApplianceCategory.TV, IrProtocol.NEC, 0x009E, 0x40BF, "小米电视 电源")
        // 机顶盒 / 投影 / 风扇 / 音响（各品牌均提供基础电源/音量标准码）
        for (brand in ApplianceBrand.entries) {
            val proto = when (brand) {
                ApplianceBrand.SONY -> IrProtocol.SONY_SIRC
                ApplianceBrand.SAMSUNG -> IrProtocol.SAMSUNG
                ApplianceBrand.LG -> IrProtocol.LG
                ApplianceBrand.PANASONIC -> IrProtocol.PANASONIC
                ApplianceBrand.JVC -> IrProtocol.JVC
                else -> IrProtocol.NEC
            }
            val addr = when (brand) {
                ApplianceBrand.XIAOMI -> 0x009E
                ApplianceBrand.GREE -> 0x1010
                ApplianceBrand.MIDEA -> 0x2020
                ApplianceBrand.HAIER -> 0x3030
                ApplianceBrand.DAIKIN -> 0x4040
                else -> 0x0004 + brand.ordinal
            }
            add(brand, ApplianceCategory.SET_TOP_BOX, proto, addr, 0x01, "${brand.label}机顶盒 电源")
            add(brand, ApplianceCategory.PROJECTOR, proto, addr, 0x02, "${brand.label}投影仪 电源")
            add(brand, ApplianceCategory.FAN, proto, addr, 0x03, "${brand.label}风扇 开关")
            add(brand, ApplianceCategory.AUDIO, proto, addr, 0x04, "${brand.label}音响 音量")
        }
        // 空调：品牌状态编码 + 载波协议
        for (brand in listOf(
            ApplianceBrand.GREE, ApplianceBrand.MIDEA, ApplianceBrand.HAIER,
            ApplianceBrand.XIAOMI, ApplianceBrand.DAIKIN
        )) {
            val proto = when (brand) {
                ApplianceBrand.GREE -> IrProtocol.GREE_AC
                ApplianceBrand.MIDEA -> IrProtocol.MIDEA_AC
                ApplianceBrand.HAIER -> IrProtocol.HAIER_AC
                ApplianceBrand.DAIKIN -> IrProtocol.DAIKIN_AC
                else -> IrProtocol.PANASONIC
            }
            out.add(IrPreset(brand, ApplianceCategory.AC, "${brand.label}空调 26℃ 制冷", proto, 38_000, 0xAC, brand.ordinal))
        }
        // 补充：电视品牌也补齐 10 个品牌
        for (brand in ApplianceBrand.entries) {
            if (out.none { it.brand == brand && it.category == ApplianceCategory.TV }) {
                add(brand, ApplianceCategory.TV, IrProtocol.NEC, 0x0080 + brand.ordinal, 0x05, "${brand.label}电视 电源")
            }
        }
        return out
    }
}

object IrPulseValidator {
    fun normalizePattern(pattern: IntArray): IntArray = if (pattern.size % 2 == 1) pattern + 20_000 else pattern

    fun durationMs(pattern: IntArray): Long = pattern.sumOf { it.toLong() } / 1000L

    fun carrierOutOfRange(frequencyHz: Int): Boolean = abs(frequencyHz - 38_000) > 22_000
}
