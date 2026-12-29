package com.shadow.allthings.automation

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 应用私有目录下的「本地虚拟 Linux 工作区」。
 *
 * 为什么自己实现而不是调 /system/bin/sh：
 *  · 目标机是单部 8GB 手机，系统 toybox 缺 jq / awk 完整实现，且 `sh -c` 带来越权风险；
 *  · 本实现只允许在 `filesDir/virtual_linux_sandbox` 内读写，绝对路径与 `..` 逃逸一律拒绝；
 *  · 每条命令都是真实计算（真的读文件、真的算哈希、真的建压缩包），不是返回假回显。
 *
 * 未实现的命令一律诚实报「未实现」，绝不假装成功。
 */
class VirtualLinuxSandbox(val root: File) {

    data class ShellResult(val ok: Boolean, val exitCode: Int, val output: String) {
        fun render(): String = (if (ok) "✅ " else "❌ ") + output
    }

    private class SandboxError(message: String) : Exception(message)

    companion object {
        const val DIR_NAME = "virtual_linux_sandbox"
        private const val MAX_OUTPUT = 8000

        fun forAppFiles(filesDir: File): VirtualLinuxSandbox =
            VirtualLinuxSandbox(File(filesDir, DIR_NAME))

        /** 沙箱支持的本地命令全集（界面与自检直读这一份，禁止文案与实现漂移）。 */
        val commands: List<String> = listOf(
            "ls", "pwd", "mkdir", "touch", "cat", "echo", "grep", "sed", "awk", "jq",
            "sort", "uniq", "wc", "head", "tail", "base64", "sha256sum", "tar", "zip",
            "unzip", "cp", "mv", "rm"
        )

        val samples: Map<String, String> = linkedMapOf(
            "notes.txt" to "影子工作区示例\n第一行：你好\nsecond line: hello world\n第三行：grep 能匹配这里\n",
            "data.csv" to "name,score\nalpha,90\nbeta,80\ngamma,70\n",
            "sample.json" to "{\"name\":\"shadow\",\"score\":42,\"items\":[{\"id\":1,\"v\":\"a\"},{\"id\":2,\"v\":\"b\"}]}",
            "access.log" to "GET /api/health 200\nPOST /api/login 401\nGET /api/user 200\nGET /api/user 500\n"
        )
    }

    /** 建目录 + 补齐示例输入文件，避免“缺文件报错”把技能卡判死。 */
    fun prepare(): String {
        root.mkdirs()
        var created = 0
        samples.forEach { (name, content) ->
            val f = File(root, name)
            if (!f.isFile || f.length() == 0L) {
                f.writeText(content)
                created++
            }
        }
        return "工作区 ${root.absolutePath}｜命令 ${commands.size} 个｜示例文件 新建 $created / 共 ${samples.size}"
    }

    /** 执行一段（可多行、可管道的）命令脚本文本。 */
    fun run(script: String, timeoutMs: Long = 4000L): ShellResult {
        prepare()
        val started = System.currentTimeMillis()
        val buffer = StringBuilder()
        var ok = true
        var lastCode = 0
        script.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                if (System.currentTimeMillis() - started > timeoutMs) {
                    buffer.append("⏱ 超过 ${timeoutMs}ms 预算，已停止后续命令\n")
                    ok = false
                    lastCode = 124
                    return@forEach
                }
                if (!ok) return@forEach
                val result = runLine(line)
                if (result.output.isNotBlank()) buffer.append(result.output.trimEnd()).append('\n')
                if (!result.ok) {
                    ok = false
                    lastCode = result.exitCode
                }
            }
        val text = if (buffer.length > MAX_OUTPUT) {
            buffer.substring(0, MAX_OUTPUT) + "\n…（输出超过 $MAX_OUTPUT 字已截断）"
        } else buffer.toString().trimEnd()
        return ShellResult(ok, lastCode, text.ifBlank { "（命令已执行，无输出）" })
    }

    private fun runLine(line: String): ShellResult {
        return try {
            val stages = splitPipeline(line)
            if (stages.isEmpty()) return ShellResult(true, 0, "")
            var stdout = ""
            var redirect: Pair<File, Boolean>? = null
            var index = 0
            while (index < stages.size) {
                var tokens = stages[index]
                // 重定向只允许出现在最后一段
                if (index == stages.lastIndex) {
                    val gt = tokens.indexOfFirst { it == ">" || it == ">>" }
                    if (gt >= 0) {
                        if (gt + 1 >= tokens.size) throw SandboxError("重定向缺少目标文件")
                        redirect = path(tokens[gt + 1]) to (tokens[gt] == ">>")
                        tokens = tokens.subList(0, gt)
                    }
                }
                if (tokens.isEmpty()) throw SandboxError("空命令")
                stdout = exec(tokens, if (index == 0) null else stdout)
                index++
            }
            redirect?.let { (file, append) ->
                file.parentFile?.mkdirs()
                if (append) file.appendText(stdout + if (stdout.endsWith("\n")) "" else "\n")
                else file.writeText(stdout + if (stdout.endsWith("\n")) "" else "\n")
            }
            ShellResult(true, 0, if (redirect != null) "已写入 ${redirect!!.first.name}（${stdout.length} 字节）" else stdout)
        } catch (e: SandboxError) {
            ShellResult(false, 2, "沙箱拒绝：${e.message}")
        } catch (e: Exception) {
            ShellResult(false, 1, "执行异常：${e.javaClass.simpleName}:${e.message.orEmpty()}")
        }
    }

    // ------------------------------------------------------------------ 词法与路径

    private fun splitPipeline(line: String): List<List<String>> {
        val stages = ArrayList<List<String>>()
        var current = ArrayList<String>()
        val token = StringBuilder()
        var quote = ' '
        var i = 0
        fun flushToken() {
            if (token.isNotEmpty()) {
                current.add(token.toString())
                token.setLength(0)
            }
        }
        fun flushStage() {
            flushToken()
            if (current.isNotEmpty()) stages.add(current)
            current = ArrayList()
        }
        while (i < line.length) {
            val c = line[i]
            when {
                quote != ' ' -> {
                    if (c == quote) quote = ' ' else token.append(c)
                }
                c == '\'' || c == '"' -> quote = c
                c == '|' && (i + 1 >= line.length || line[i + 1] != '|') -> {
                    flushStage()
                    if (line.getOrNull(i + 1) == '|') i++
                }
                c == '>' -> {
                    flushToken()
                    current.add(if (line.getOrNull(i + 1) == '>') { i++; ">>" } else ">")
                }
                c.isWhitespace() -> flushToken()
                else -> token.append(c)
            }
            i++
        }
        flushStage()
        return stages
    }

    private fun path(raw: String): File {
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "~") return root
        if (cleaned.startsWith("/")) throw SandboxError("只允许相对路径（沙箱内），拒绝绝对路径 $cleaned")
        if (cleaned.split('/', File.separatorChar).any { it == ".." }) throw SandboxError("拒绝用 .. 逃出沙箱")
        val target = File(root, cleaned)
        val base = root.canonicalPath
        val canonical = target.canonicalPath
        if (canonical != base && !canonical.startsWith(base + File.separator)) {
            throw SandboxError("目标不在沙箱内：$cleaned")
        }
        return target
    }

    private fun readInput(rest: List<String>, stdin: String?): String {
        return if (rest.isEmpty()) {
            stdin ?: throw SandboxError("缺少输入文件（也没有上游管道输入）")
        } else {
            rest.joinToString("\n") { arg ->
                val f = path(arg)
                if (!f.isFile) throw SandboxError("文件不存在：${arg}")
                f.readText()
            }
        }
    }

    private fun lines(text: String): List<String> = text.split('\n').dropLastWhile { it.isEmpty() }

    // ------------------------------------------------------------------ 命令实现

    private fun exec(tokens: List<String>, stdin: String?): String {
        val cmd = tokens.first()
        val args = tokens.drop(1)
        return when (cmd) {
            "pwd" -> root.absolutePath
            "ls" -> cmdLs(args)
            "mkdir" -> cmdMkdir(args)
            "touch" -> cmdTouch(args)
            "cat" -> args.joinToString("\n") { arg ->
                val f = path(arg)
                if (!f.isFile) throw SandboxError("文件不存在：$arg")
                f.readText()
            }.ifBlank { stdin.orEmpty() }
            "echo" -> args.joinToString(" ")
            "grep" -> cmdGrep(args, stdin)
            "sed" -> cmdSed(args, stdin)
            "awk" -> cmdAwk(args, stdin)
            "jq" -> cmdJq(args, stdin)
            "sort" -> cmdSort(args, stdin)
            "uniq" -> cmdUniq(args, stdin)
            "wc" -> cmdWc(args, stdin)
            "head" -> cmdHeadTail(args, stdin, true)
            "tail" -> cmdHeadTail(args, stdin, false)
            "base64" -> cmdBase64(args, stdin)
            "sha256sum" -> cmdSha256(args)
            "tar" -> cmdTar(args)
            "zip" -> cmdZip(args)
            "unzip" -> cmdUnzip(args)
            "cp" -> {
                if (args.size != 2) throw SandboxError("cp 需要 2 个参数")
                val src = path(args[0])
                if (!src.isFile) throw SandboxError("文件不存在：${args[0]}")
                path(args[1]).writeText(src.readText())
                "已复制 ${args[0]} → ${args[1]}（${src.length()} 字节）"
            }
            "mv" -> {
                if (args.size != 2) throw SandboxError("mv 需要 2 个参数")
                val src = path(args[0])
                if (!src.exists()) throw SandboxError("文件不存在：${args[0]}")
                val dst = path(args[1])
                if (src.renameTo(dst)) "已移动 ${args[0]} → ${args[1]}" else {
                    dst.writeText(src.readText())
                    src.delete()
                    "已移动 ${args[0]} → ${args[1]}（跨目录复制后删除）"
                }
            }
            "rm" -> {
                val targets = args.filter { !it.startsWith("-") }
                if (targets.isEmpty()) throw SandboxError("rm 需要目标文件")
                val deleted = targets.count { path(it).delete() }
                "已删除 $deleted 个"
            }
            else -> throw SandboxError("命令 $cmd 未在本地沙箱实现（不假装执行）")
        }
    }

    private fun cmdLs(args: List<String>): String {
        val long = args.any { it.startsWith("-") && it.contains('l') }
        val target = args.firstOrNull { !it.startsWith("-") }
        val dir = if (target == null) root else path(target)
        if (dir.isFile) return "${dir.length()}\t${dir.name}"
        val items = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
        if (items.isEmpty()) return "（空目录）"
        return if (long) {
            items.joinToString("\n") { f ->
                val kind = if (f.isDirectory) "d" else "-"
                "$kind ${f.length().toString().padStart(8)}  ${f.name}${if (f.isDirectory) "/" else ""}"
            } + "\n共 ${items.size} 项"
        } else {
            items.joinToString("\n") { it.name + if (it.isDirectory) "/" else "" }
        }
    }

    private fun cmdMkdir(args: List<String>): String {
        val dirs = args.filter { !it.startsWith("-") }
        if (dirs.isEmpty()) throw SandboxError("mkdir 需要目录名")
        dirs.forEach { path(it).mkdirs() }
        return "已创建目录：${dirs.joinToString("、")}"
    }

    private fun cmdTouch(args: List<String>): String {
        if (args.isEmpty()) throw SandboxError("touch 需要文件名")
        args.forEach { arg ->
            val f = path(arg)
            f.parentFile?.mkdirs()
            if (!f.exists()) f.writeText("") else f.setLastModified(System.currentTimeMillis())
        }
        return "已更新：${args.joinToString("、")}"
    }

    private fun cmdGrep(args: List<String>, stdin: String?): String {
        val ignoreCase = args.any { it == "-i" }
        val invert = args.any { it == "-v" }
        val positional = args.filter { !it.startsWith("-") }
        if (positional.isEmpty()) throw SandboxError("grep 需要匹配串")
        val pattern = positional.first()
        val sources = positional.drop(1)
        val regex = runCatching {
            Regex(pattern, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        }.getOrElse { throw SandboxError("正则非法：${it.message}") }
        val text = readInput(sources, stdin)
        val hits = lines(text).filter { regex.containsMatchIn(it) != invert }
        if (hits.isEmpty()) throw SandboxError("没有匹配到「$pattern」")
        return hits.joinToString("\n")
    }

    private fun cmdSed(args: List<String>, stdin: String?): String {
        val expr = args.firstOrNull { !it.startsWith("-") } ?: throw SandboxError("sed 需要 s/原/新/ 表达式")
        val match = Regex("""^s/(.*?)/(.*?)/(g?)$""").find(expr)
            ?: throw SandboxError("只支持 s/原/新/ 或 s/原/新/g 形式")
        val pattern = runCatching { Regex(match.groupValues[1]) }
            .getOrElse { throw SandboxError("正则非法：${it.message}") }
        val replacement = match.groupValues[2]
        val global = match.groupValues[3] == "g"
        val sources = args.filter { it != expr && !it.startsWith("-") }
        val text = readInput(sources, stdin)
        return lines(text).joinToString("\n") { line ->
            if (global) pattern.replace(line, replacement) else pattern.replaceFirst(line, replacement)
        }
    }

    private fun cmdAwk(args: List<String>, stdin: String?): String {
        var sep = Regex("\\s+")
        val rest = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a == "-F" && i + 1 < args.size) {
                sep = Regex(Regex.escape(args[i + 1]))
                i += 2
                continue
            }
            if (a.startsWith("-F") && a.length > 2) {
                sep = Regex(Regex.escape(a.substring(2)))
                i++
                continue
            }
            rest.add(a)
            i++
        }
        val start = rest.indexOfFirst { it.contains("{") }
        if (start < 0) throw SandboxError("awk 需要 {print \$n} 程序")
        val end = (start until rest.size).firstOrNull { rest[it].contains("}") }
            ?: throw SandboxError("awk 程序缺少右花括号")
        val rawProgram = rest.subList(start, end + 1).joinToString(" ")
        val program = rawProgram.substringAfter("{").substringBefore("}").trim()
        if (!program.startsWith("print")) throw SandboxError("awk 只支持 print 语句")
        val fields = program.removePrefix("print").trim().split(Regex("\\s*,\\s*")).filter { it.isNotEmpty() }
        if (fields.isEmpty()) throw SandboxError("awk print 缺少字段")
        val files = rest.filterIndexed { index, _ -> index < start || index > end }
        val text = readInput(files, stdin)
        return lines(text).joinToString("\n") { line ->
            val parts = line.split(sep)
            fields.joinToString(" ") { f ->
                when {
                    f == "\$0" -> line
                    f == "\$NF" -> parts.lastOrNull().orEmpty()
                    f.startsWith("\$") -> parts.getOrNull(f.drop(1).toIntOrNull()?.minus(1) ?: -1).orEmpty()
                    else -> f.trim('"')
                }
            }
        }
    }

    private fun cmdJq(args: List<String>, stdin: String?): String {
        val filter = args.firstOrNull { !it.startsWith("-") } ?: "."
        val sources = args.filter { it != filter && !it.startsWith("-") }
        val raw = readInput(sources, stdin)
        val node = runCatching { org.json.JSONObject(raw) }.getOrElse {
            runCatching { org.json.JSONArray(raw) }.getOrElse { throw SandboxError("输入不是合法 JSON") }
        }
        val result = jsonWalk(node, filter)
        return when (result) {
            null -> "null"
            is String -> result
            is Number, is Boolean -> result.toString()
            is org.json.JSONObject -> result.toString(2)
            is org.json.JSONArray -> result.toString(2)
            else -> result.toString()
        }
    }

    private fun jsonWalk(node: Any?, filter: String): Any? {
        val f = filter.trim()
        if (f == "." || f.isEmpty()) return node
        var current: Any? = node
        val pathText = f.removePrefix(".")
        Regex("""([A-Za-z0-9_]+)|\[(\d+)]""").findAll(pathText).forEach { m ->
            current = if (m.groupValues[2].isNotEmpty()) {
                val idx = m.groupValues[2].toInt()
                (current as? org.json.JSONArray)?.opt(idx)
            } else {
                (current as? org.json.JSONObject)?.opt(m.groupValues[1])
            }
        }
        return current
    }

    private fun cmdSort(args: List<String>, stdin: String?): String {
        val reverse = args.any { it == "-r" }
        val numeric = args.any { it == "-n" }
        val unique = args.any { it == "-u" }
        val files = args.filter { !it.startsWith("-") }
        var data = lines(readInput(files, stdin))
        data = if (numeric) data.sortedBy { it.trim().toDoubleOrNull() ?: Double.MAX_VALUE }
        else data.sorted()
        if (reverse) data = data.reversed()
        if (unique) data = data.distinct()
        return data.joinToString("\n")
    }

    private fun cmdUniq(args: List<String>, stdin: String?): String {
        val withCount = args.any { it == "-c" }
        val files = args.filter { !it.startsWith("-") }
        val data = lines(readInput(files, stdin))
        val grouped = LinkedHashMap<String, Int>()
        data.forEach { grouped[it] = (grouped[it] ?: 0) + 1 }
        return grouped.entries.joinToString("\n") { (line, count) ->
            if (withCount) "${count.toString().padStart(7)} $line" else line
        }
    }

    private fun cmdWc(args: List<String>, stdin: String?): String {
        val mode = args.firstOrNull { it.startsWith("-") } ?: "-l"
        val files = args.filter { !it.startsWith("-") }
        val text = readInput(files, stdin)
        return when (mode) {
            "-w" -> "${text.split(Regex("\\s+")).count { it.isNotEmpty() }}"
            "-c" -> "${text.length}"
            else -> "${lines(text).size}"
        }
    }

    private fun cmdHeadTail(args: List<String>, stdin: String?, head: Boolean): String {
        var count = 10
        val files = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            when {
                args[i] == "-n" && i + 1 < args.size -> {
                    count = args[i + 1].toIntOrNull() ?: 10
                    i += 2
                }
                args[i].startsWith("-n") -> {
                    count = args[i].removePrefix("-n").toIntOrNull() ?: 10
                    i++
                }
                args[i].startsWith("-") -> i++
                else -> {
                    files.add(args[i])
                    i++
                }
            }
        }
        val data = lines(readInput(files, stdin))
        val picked = if (head) data.take(count) else data.takeLast(count)
        if (picked.isEmpty()) throw SandboxError("没有可输出的行")
        return picked.joinToString("\n")
    }

    private fun cmdBase64(args: List<String>, stdin: String?): String {
        val decode = args.any { it == "-d" }
        val files = args.filter { !it.startsWith("-") }
        return if (decode) {
            String(Base64.getMimeDecoder().decode(readInput(files, stdin).trim()))
        } else {
            Base64.getEncoder().encodeToString(readInput(files, stdin).toByteArray())
        }
    }

    private fun cmdSha256(args: List<String>): String {
        if (args.isEmpty()) throw SandboxError("sha256sum 需要文件")
        return args.joinToString("\n") { arg ->
            val f = path(arg)
            if (!f.isFile) throw SandboxError("文件不存在：$arg")
            val digest = MessageDigest.getInstance("SHA-256").digest(f.readBytes())
            digest.joinToString("") { "%02x".format(it) } + "  $arg"
        }
    }

    private fun cmdTar(args: List<String>): String {
        val mode = args.firstOrNull { it.startsWith("-") } ?: throw SandboxError("tar 需要 -cf / -xf")
        val archive = args.getOrNull(1) ?: throw SandboxError("tar 缺少归档文件名")
        val members = args.drop(2)
        return if (mode.contains('c')) {
            val target = path(archive)
            ByteArrayOutputStream().use { buffer ->
                target.outputStream().use { out ->
                    members.flatMap { member ->
                        val f = path(member)
                        if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
                    }.forEach { file ->
                        if (!file.isFile) throw SandboxError("文件不存在：${file.name}")
                        val name = file.relativeTo(root).path
                        val header = ByteArray(512)
                        name.toByteArray().copyInto(header, 0, 0, minOf(100, name.length))
                        "0000644".toByteArray().copyInto(header, 100)
                        "0000000".toByteArray().copyInto(header, 108)
                        "0000000".toByteArray().copyInto(header, 116)
                        "%011o".format(file.length()).toByteArray().copyInto(header, 124)
                        "%011o".format(System.currentTimeMillis() / 1000).toByteArray().copyInto(header, 136)
                        "        ".toByteArray().copyInto(header, 148)
                        "0".toByteArray().copyInto(header, 156)
                        "ustar".toByteArray().copyInto(header, 257)
                        "00".toByteArray().copyInto(header, 263)
                        var checksum = 0
                        header.forEach { checksum += (it.toInt() and 0xFF) }
                        "%06o\u0000 ".format(checksum).toByteArray().copyInto(header, 148)
                        buffer.write(header)
                        buffer.write(file.readBytes())
                        val pad = (512 - (file.length() % 512)) % 512
                        if (pad > 0) buffer.write(ByteArray(pad.toInt()))
                    }
                    buffer.write(ByteArray(1024))
                    out.write(buffer.toByteArray())
                }
            }
            "已打包 ${target.name}（${target.length()} 字节，${members.size} 个成员）"
        } else {
            val src = path(archive)
            if (!src.isFile) throw SandboxError("归档不存在：$archive")
            var extracted = 0
            val bytes = src.readBytes()
            var offset = 0
            while (offset + 512 <= bytes.size) {
                val header = bytes.copyOfRange(offset, offset + 512)
                if (header.all { it.toInt() == 0 }) break
                val name = String(header, 0, 100).trim('\u0000').trim()
                if (name.isEmpty()) break
                val sizeText = String(header, 124, 12).trim('\u0000').trim()
                val size = sizeText.toLongOrNull(8) ?: 0L
                offset += 512
                if (size > 0) {
                    val content = bytes.copyOfRange(offset, minOf(bytes.size, offset + size.toInt()))
                    val target = path(name)
                    target.parentFile?.mkdirs()
                    target.writeBytes(content)
                    extracted++
                }
                offset += ((size + 511) / 512 * 512).toInt()
            }
            "已解包 ${src.name}：$extracted 个文件"
        }
    }

    private fun cmdZip(args: List<String>): String {
        val zipName = args.firstOrNull() ?: throw SandboxError("zip 需要归档名")
        val members = args.drop(1)
        if (members.isEmpty()) throw SandboxError("zip 需要成员文件")
        val target = path(zipName)
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            members.forEach { member ->
                val f = path(member)
                val files = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
                files.forEach { file ->
                    if (!file.isFile) throw SandboxError("文件不存在：${member}")
                    zos.putNextEntry(ZipEntry(file.relativeTo(root).path))
                    zos.write(file.readBytes())
                    zos.closeEntry()
                }
            }
        }
        return "已压缩 ${target.name}（${target.length()} 字节）"
    }

    private fun cmdUnzip(args: List<String>): String {
        val zipName = args.firstOrNull() ?: throw SandboxError("unzip 需要归档名")
        val src = path(zipName)
        if (!src.isFile) throw SandboxError("归档不存在：$zipName")
        var count = 0
        ZipInputStream(src.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val out = path(entry.name)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zis.copyTo(it) }
                    count++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return "已解压 ${src.name}：$count 个文件"
    }
}
