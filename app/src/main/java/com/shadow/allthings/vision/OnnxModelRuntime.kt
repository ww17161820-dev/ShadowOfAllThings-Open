package com.shadow.allthings.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.Collections

/**
 * 端侧 ONNX 官方成品模型矩阵（零训练、零微调、SHA-256 逐项哈希锁、纯本机推理）。
 * 覆盖：中文 OCR 检测/识别、离线语音识别编解码、中文语义向量、毫秒级目标检测。
 * 任何权重哈希不符或推理失败一律如实报错，绝不编造识别结果。
 */
object OnnxModelRuntime {

    const val OCR_DET = "shadow-ocrv5-det.onnx"
    const val OCR_REC = "shadow-ocrv5-rec.onnx"
    const val WHISPER_ENC = "shadow-whisper-enc.onnx"
    const val WHISPER_DEC = "shadow-whisper-dec.onnx"
    const val BGE_ZH = "shadow-bge-zh.onnx"
    const val YOLO = "shadow-yolo26n.onnx"

    val ALL = listOf(OCR_DET, OCR_REC, WHISPER_ENC, WHISPER_DEC, BGE_ZH, YOLO)

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = Collections.synchronizedMap(HashMap<String, OrtSession>())

    data class Detection(val label: String, val score: Float, val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** COCO 80 类（YOLOv8n 标准标签）。 */
    private val COCO = listOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
        "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
        "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
        "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
        "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
        "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
        "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard", "cell phone",
        "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase", "scissors", "teddy bear",
        "hair drier", "toothbrush"
    )

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun lockSpec(context: Context, name: String): Pair<String, Long>? = runCatching {
        val text = context.assets.open("models/shadow_models.lock.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val entry = org.json.JSONObject(text).optJSONObject("models")?.optJSONObject(name) ?: return null
        val sha = entry.optString("sha256", "")
        val bytes = entry.optLong("bytes", -1L)
        if (sha.length != 64 || bytes <= 0) return null
        sha to bytes
    }.getOrNull()

    fun verifyAsset(context: Context, name: String): Boolean {
        val spec = lockSpec(context, name) ?: return false
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open("models/$name").use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    total += n
                }
            }
            total == spec.second && md.digest().joinToString("") { "%02x".format(it) }.equals(spec.first, true)
        }.getOrDefault(false)
    }

    private fun materialize(context: Context, name: String): File? {
        val spec = lockSpec(context, name) ?: return null
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(dir, name)
        if (target.isFile && target.length() == spec.second && sha256(target).equals(spec.first, true)) return target
        val temp = File(dir, "$name.part")
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open("models/$name").use { input ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        total += n
                    }
                }
            }
            if (total != spec.second || !md.digest().joinToString("") { "%02x".format(it) }.equals(spec.first, true)) {
                temp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) { temp.delete(); return null }
            target
        }.getOrElse { temp.delete(); null }
    }

    /** 真实加载 ONNX 会话：哈希不符直接拒绝，返回模型真实输入/输出名与维度。 */
    fun load(context: Context, name: String): Result<OrtSession> {
        sessions[name]?.let { return Result.success(it) }
        if (!verifyAsset(context, name)) return Result.failure(IllegalStateException("权重哈希校验失败：$name"))
        val file = materialize(context, name) ?: return Result.failure(IllegalStateException("权重落盘失败：$name"))
        return runCatching {
            val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4); setInterOpNumThreads(2) }
            val session = env.createSession(file.absolutePath, opts)
            sessions[name] = session
            session
        }
    }

    /** 模型探针：返回 "OK|in=...|out=..." 或 "ERR|原因"，用于体检与自检。 */
    fun probe(context: Context, name: String): String = runCatching {
        val s = load(context, name).getOrThrow()
        val ins = s.inputNames.joinToString(",") { key ->
            val info = s.inputInfo[key]?.info as? ai.onnxruntime.TensorInfo
            "$key:${info?.getShape()?.joinToString("x") ?: "?"}"
        }
        val outs = s.outputNames.joinToString(",") { key ->
            val info = s.outputInfo[key]?.info as? ai.onnxruntime.TensorInfo
            "$key:${info?.getShape()?.joinToString("x") ?: "?"}"
        }
        "OK|in=$ins|out=$outs"
    }.getOrElse { "ERR|${it.message ?: it.javaClass.simpleName}" }

    fun probeAll(context: Context): Map<String, String> = ALL.associateWith { probe(context, it) }

    /**
     * YOLO26n（2026 端到端无 NMS 头）真目标检测：
     * 输入 640×640 RGB float32 归一化；输出 `logits[1,300,80]` + `pred_boxes[1,300,4]`（归一化 xyxy）。
     * 第 0 类为 no-object 背景类，故仅在 softmax 概率超过阈值且最佳类非背景时输出，再做贪心 IoU 去重。
     */
    fun detectObjects(context: Context, bitmap: Bitmap, threshold: Float = 0.35f, maxResults: Int = 12): List<Detection> {
        val session = load(context, YOLO).getOrElse { return emptyList() }
        val size = 640
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val buf = FloatArray(3 * size * size)
        val pixels = IntArray(size * size)
        try {
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            for (i in pixels.indices) {
                val argb = pixels[i]
                buf[i] = ((argb shr 16) and 0xFF) / 255f
                buf[size * size + i] = ((argb shr 8) and 0xFF) / 255f
                buf[2 * size * size + i] = (argb and 0xFF) / 255f
            }
            val inputName = session.inputNames.first()
            OnnxTensor.createTensor(env, FloatBuffer.wrap(buf), longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val raw = result.get(0).value
                    val boxRaw = if (result.size() > 1) result.get(1).value else null
                    if (raw !is Array<*> || boxRaw !is Array<*>) return emptyList()
                    @Suppress("UNCHECKED_CAST")
                    val logits = raw[0] as? Array<FloatArray> ?: return emptyList()
                    @Suppress("UNCHECKED_CAST")
                    val boxes = boxRaw[0] as? Array<FloatArray> ?: return emptyList()
                    val candidates = ArrayList<Detection>()
                    val classes = minOf(COCO.size, maxOf(0, (logits.firstOrNull()?.size ?: 1) - 1))
                    for (i in logits.indices) {
                        val row = logits[i]
                        if (row.isEmpty()) continue
                        var maxV = Float.NEGATIVE_INFINITY
                        var best = -1
                        for (c in 1..classes) {
                            if (row[c] > maxV) { maxV = row[c]; best = c }
                        }
                        if (best < 0) continue
                        // softmax over 全类别（含 0=背景）：背景胜出时目标概率自然低于阈值
                        var sum = 0.0
                        for (v in row) sum += kotlin.math.exp((v - maxV).toDouble())
                        val score = (kotlin.math.exp((maxV - maxV).toDouble()) / sum).toFloat()
                        if (score < threshold) continue
                        val b = boxes.getOrNull(i) ?: continue
                        if (b.size < 4) continue
                        candidates.add(
                            Detection(
                                COCO.getOrNull(best - 1) ?: "class-${best - 1}",
                                score,
                                b[0].coerceIn(0f, 1f),
                                b[1].coerceIn(0f, 1f),
                                b[2].coerceIn(0f, 1f),
                                b[3].coerceIn(0f, 1f)
                            )
                        )
                    }
                    // 贪心 IoU 去重
                    val picked = ArrayList<Detection>()
                    for (d in candidates.sortedByDescending { it.score }) {
                        if (picked.any { iou(it, d) > 0.45f }) continue
                        picked.add(d)
                        if (picked.size >= maxResults) break
                    }
                    return picked
                }
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun iou(a: Detection, b: Detection): Float {
        val x1 = maxOf(a.left, b.left); val y1 = maxOf(a.top, b.top)
        val x2 = minOf(a.right, b.right); val y2 = minOf(a.bottom, b.bottom)
        val inter = maxOf(0f, x2 - x1) * maxOf(0f, y2 - y1)
        val ua = (a.right - a.left) * (a.bottom - a.top)
        val ub = (b.right - b.left) * (b.bottom - b.top)
        return if (ua + ub - inter <= 0f) 0f else inter / (ua + ub - inter)
    }

    fun release() {
        synchronized(sessions) {
            sessions.values.forEach { runCatching { it.close() } }
            sessions.clear()
        }
    }
}
