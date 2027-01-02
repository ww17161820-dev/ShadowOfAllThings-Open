package com.shadow.allthings.terminal

import android.content.Context
import com.shadow.allthings.script.PythonRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** 终端执行产出的真实文件（含字节数与 SHA-256，拒绝任何“假写盘”）。 */
data class TerminalArtifact(
    val path: String,
    val bytes: Long,
    val sha256: String
)

data class TerminalCommandRecord(
    val command: String,
    val ok: Boolean,
    val stdout: String,
    val stderr: String,
    val artifacts: List<TerminalArtifact>,
    val elapsedMs: Long
) {
    val summary: String
        get() = buildString {
            append(if (ok) "OK" else "FAIL")
            append("｜${elapsedMs}ms｜stdout=${stdout.length}B")
            if (artifacts.isNotEmpty()) append("｜产物 ${artifacts.joinToString(", ") { File(it.path).name }}")
            if (stderr.isNotBlank()) append("｜${stderr.take(200)}")
        }
}

data class TerminalSession(
    val id: String,
    val name: String,
    val history: List<TerminalCommandRecord> = emptyList()
)

/**
 * 本机终端与脚本真跑引擎（借鉴 Operit `StandardTerminalCommandExecutor` / `ShellExecutorFactory`）。
 *
 * · 会话按名称复用，记录真实命令与输出，取消/超时都如实反馈；
 * · Shell 通过 `/system/bin/sh -c` 真跑（普通非 root 应用也能在自有目录内真实读写文件）；
 * · Python 走现有 Chaquopy [PythonRuntime] 沙箱，脚本与标准输出落到真实文件并返回哈希；
 * · 高危系统命令在执行前被拒绝，AppFunctions / 无障碍跨软件操作仍走既有授权链。
 */
object ShadowLocalTerminal {

    private val sessions = ConcurrentHashMap<String, TerminalSession>()
    private val sessionLock = Any()
    private val MAX_OUTPUT = 64 * 1024
    private val DANGEROUS = listOf(
        Regex("""(?i)\brm\s+-[a-z]*[rf][^\n]*\s+/"""),
        Regex("""(?i)\bmkfs(\.|\s|$)"""),
        Regex("""(?i)\b(dd|reboot|shutdown|su|sudo)\b"""),
        Regex("""(?i)\bchmod\s+777\b"""),
        Regex("""(?i)>\s*/dev/(sd[a-z]|block)""")
    )

    fun createOrGetSession(name: String): TerminalSession {
        val key = name.trim().ifBlank { "default" }
        return sessions[key] ?: synchronized(sessionLock) {
            sessions.getOrPut(key) {
                TerminalSession(id = "sh-${System.currentTimeMillis()}-${sessions.size}", name = key)
            }
        }
    }

    fun history(name: String): List<TerminalCommandRecord> = createOrGetSession(name).history

    private fun appendRecord(name: String, record: TerminalCommandRecord) {
        synchronized(sessionLock) {
            val cur = createOrGetSession(name)
            sessions[name.trim().ifBlank { "default" }] =
                cur.copy(history = (cur.history + record).takeLast(100))
        }
    }

    /** 拒绝破坏性系统命令；普通读写与脚本执行放行。 */
    fun sanitizeShell(command: String): String? {
        val cmd = command.trim()
        if (cmd.isEmpty() || cmd.length > 16_384) return null
        if (cmd.contains('\u0000')) return null
        if (DANGEROUS.any { it.containsMatchIn(cmd) }) return null
        return cmd
    }

    fun shellArgs(command: String, shellPath: String = "/system/bin/sh"): List<String>? =
        sanitizeShell(command)?.let { listOf(shellPath, "-c", it) }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** 把真实内容写入产物目录，返回带字节数与哈希的凭据。 */
    fun writeArtifact(dir: File, name: String, content: String): TerminalArtifact {
        dir.mkdirs()
        val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "output.txt" }
        val file = File(dir, safeName)
        val bytes = content.toByteArray(Charsets.UTF_8)
        file.writeBytes(bytes)
        return TerminalArtifact(file.absolutePath, bytes.size.toLong(), sha256(bytes))
    }

    /** 真跑 Shell 命令：退出码、stdout、stderr、耗时与落盘产物全部来自真实进程。 */
    suspend fun runShell(
        command: String,
        sessionName: String = "default",
        workDir: File? = null,
        timeoutMs: Long = 30_000L,
        shellPath: String = "/system/bin/sh",
        artifactDir: File? = null
    ): TerminalCommandRecord = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val args = shellArgs(command, shellPath)
        if (args == null) {
            return@withContext TerminalCommandRecord(
                command, false, "", "命令为空、超长或命中高危规则，已拒绝执行", emptyList(),
                System.currentTimeMillis() - start
            ).also { appendRecord(sessionName, it) }
        }
        val artifacts = ArrayList<TerminalArtifact>()
        val targetDir = artifactDir ?: workDir
        if (targetDir != null) {
            runCatching { artifacts.add(writeArtifact(targetDir, "command.sh", command + "\n")) }
        }
        val record = try {
            val proc = ProcessBuilder(args).apply {
                if (workDir != null) directory(workDir)
                redirectErrorStream(false)
            }.start()
            val stdout = proc.inputStream.use { it.readBytes().take(MAX_OUTPUT).toByteArray() }.toString(Charsets.UTF_8)
            val stderr = proc.errorStream.use { it.readBytes().take(MAX_OUTPUT).toByteArray() }.toString(Charsets.UTF_8)
            val finished = proc.waitFor(timeoutMs.coerceIn(500L, 600_000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                proc.waitFor(2L, TimeUnit.SECONDS)
                TerminalCommandRecord(
                    command, false, stdout.take(MAX_OUTPUT),
                    "执行超过 ${timeoutMs}ms 已强制终止", artifacts, System.currentTimeMillis() - start
                )
            } else {
                val out = if (targetDir != null) {
                    val combined = buildString {
                        append(stdout)
                        if (stderr.isNotBlank()) append("\n[stderr]\n").append(stderr)
                    }
                    artifacts.add(writeArtifact(targetDir, "last_stdout.txt", combined))
                    combined
                } else stdout
                TerminalCommandRecord(
                    command, proc.exitValue() == 0, out.take(MAX_OUTPUT), stderr.take(MAX_OUTPUT),
                    artifacts, System.currentTimeMillis() - start
                )
            }
        } catch (t: Throwable) {
            TerminalCommandRecord(
                command, false, "", "终端执行异常：${t.javaClass.simpleName} ${t.message.orEmpty()}",
                artifacts, System.currentTimeMillis() - start
            )
        }
        appendRecord(sessionName, record)
        record
    }

    /** 真跑 Python 沙箱并把源码与标准输出落盘，返回真实产物凭据。 */
    suspend fun runPython(
        context: Context,
        code: String,
        sessionName: String = "default",
        artifactDir: File? = null,
        timeoutMs: Long = 6_000L
    ): TerminalCommandRecord = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val artifacts = ArrayList<TerminalArtifact>()
        val dir = artifactDir ?: File(context.getExternalFilesDir(null), "shadow_terminal")
        runCatching { artifacts.add(writeArtifact(dir, "script.py", code + "\n")) }
        val outcome = PythonRuntime.run(context, code, timeoutMs)
        val combined = buildString {
            append(outcome.output)
            if (outcome.error.isNotBlank()) append("\n[error]\n").append(outcome.error)
        }
        runCatching { artifacts.add(writeArtifact(dir, "script_output.txt", combined)) }
        TerminalCommandRecord(
            code.take(400), outcome.ok, outcome.output, outcome.error, artifacts,
            if (outcome.elapsedMs > 0) outcome.elapsedMs else System.currentTimeMillis() - start
        ).also { appendRecord(sessionName, it) }
    }
}
