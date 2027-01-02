package com.shadow.allthings.cas

import kotlin.math.*

/**
 * v2.0 真符号计算内核（零模型）：
 * 1) 递归下降表达式求值；
 * 2) 符号化简 / 求导 / 基础积分（多项式、sin/cos/exp）；
 * 3) 线性方程组高斯消元；
 * 4) 化学方程式整数配平；
 * 5) Android 端可选加载 assets/cas/algebrite.js（纯 JS，MIT）在 QuickJS 中做更复杂化简。
 *
 * 所有不支持的情况返回明确错误，绝不返回固定示例假输出。
 */
object CasEngine {

    @Volatile private var runtime: com.shadow.allthings.core.ShadowRuntime? = null

    /** 装配层注入核心运行时（用于读取内置 Algebrite 资产）。 */
    fun attach(runtime: com.shadow.allthings.core.ShadowRuntime) {
        this.runtime = runtime
    }

    sealed interface Expr {
        data class Num(val v: Double) : Expr
        data class Var(val name: String) : Expr
        data class Add(val l: Expr, val r: Expr) : Expr
        data class Sub(val l: Expr, val r: Expr) : Expr
        data class Mul(val l: Expr, val r: Expr) : Expr
        data class Div(val l: Expr, val r: Expr) : Expr
        data class Pow(val l: Expr, val r: Expr) : Expr
        data class Neg(val v: Expr) : Expr
        data class Fn(val name: String, val arg: Expr) : Expr
    }

    private class Parser(private val src: String) {
        private var i = 0

        fun parse(): Expr {
            val e = expr()
            skip()
            if (i != src.length) error("无法解析位置 $i：${src.substring(i).take(20)}")
            return e
        }

        private fun skip() { while (i < src.length && src[i].isWhitespace()) i++ }

        private fun peek(): Char? { skip(); return src.getOrNull(i) }

        private fun expr(): Expr {
            var left = term()
            while (true) {
                when (peek()) {
                    '+' -> { i++; left = Expr.Add(left, term()) }
                    '-' -> { i++; left = Expr.Sub(left, term()) }
                    else -> return left
                }
            }
        }

        private fun term(): Expr {
            var left = power()
            while (true) {
                when (peek()) {
                    '*' -> { i++; left = Expr.Mul(left, power()) }
                    '/' -> { i++; left = Expr.Div(left, power()) }
                    else -> return left
                }
            }
        }

        private fun power(): Expr {
            val base = unary()
            if (peek() == '^') { i++; return Expr.Pow(base, power()) }
            return base
        }

        private fun unary(): Expr {
            if (peek() == '-') { i++; return Expr.Neg(unary()) }
            if (peek() == '+') { i++; return unary() }
            return atom()
        }

        private fun atom(): Expr {
            skip()
            if (i >= src.length) error("表达式意外结束")
            val c = src[i]
            if (c == '(') {
                i++
                val e = expr()
                if (peek() != ')') error("缺少右括号")
                i++
                return e
            }
            if (c.isDigit() || c == '.') {
                val start = i
                while (i < src.length && (src[i].isDigit() || src[i] == '.')) i++
                val v = src.substring(start, i).toDoubleOrNull() ?: error("非法数字")
                return Expr.Num(v)
            }
            if (c.isLetter()) {
                val start = i
                while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                val name = src.substring(start, i)
                if (peek() == '(') {
                    i++
                    val arg = expr()
                    if (peek() != ')') error("函数 $name 缺少右括号")
                    i++
                    return Expr.Fn(name.lowercase(), arg)
                }
                return when (name.lowercase()) {
                    "pi" -> Expr.Num(Math.PI)
                    "e" -> Expr.Num(Math.E)
                    else -> Expr.Var(name)
                }
            }
            error("非法字符：$c")
        }
    }

    fun parse(expr: String): Result<Expr> = runCatching { Parser(expr).parse() }

    fun simplify(e: Expr): Expr = when (e) {
        is Expr.Num, is Expr.Var -> e
        is Expr.Neg -> when (val v = simplify(e.v)) {
            is Expr.Num -> Expr.Num(-v.v)
            is Expr.Neg -> v.v
            else -> Expr.Neg(v)
        }
        is Expr.Add -> {
            val a = simplify(e.l); val b = simplify(e.r)
            when {
                a is Expr.Num && b is Expr.Num -> Expr.Num(a.v + b.v)
                a is Expr.Num && a.v == 0.0 -> b
                b is Expr.Num && b.v == 0.0 -> a
                else -> Expr.Add(a, b)
            }
        }
        is Expr.Sub -> {
            val a = simplify(e.l); val b = simplify(e.r)
            when {
                a is Expr.Num && b is Expr.Num -> Expr.Num(a.v - b.v)
                b is Expr.Num && b.v == 0.0 -> a
                else -> Expr.Sub(a, b)
            }
        }
        is Expr.Mul -> {
            val a = simplify(e.l); val b = simplify(e.r)
            when {
                a is Expr.Num && b is Expr.Num -> Expr.Num(a.v * b.v)
                a is Expr.Num && a.v == 0.0 -> Expr.Num(0.0)
                b is Expr.Num && b.v == 0.0 -> Expr.Num(0.0)
                a is Expr.Num && a.v == 1.0 -> b
                b is Expr.Num && b.v == 1.0 -> a
                else -> Expr.Mul(a, b)
            }
        }
        is Expr.Div -> {
            val a = simplify(e.l); val b = simplify(e.r)
            when {
                a is Expr.Num && b is Expr.Num && b.v != 0.0 -> Expr.Num(a.v / b.v)
                a is Expr.Num && a.v == 0.0 -> Expr.Num(0.0)
                b is Expr.Num && b.v == 1.0 -> a
                else -> Expr.Div(a, b)
            }
        }
        is Expr.Pow -> {
            val a = simplify(e.l); val b = simplify(e.r)
            when {
                a is Expr.Num && b is Expr.Num -> Expr.Num(a.v.pow(b.v))
                b is Expr.Num && b.v == 0.0 -> Expr.Num(1.0)
                b is Expr.Num && b.v == 1.0 -> a
                else -> Expr.Pow(a, b)
            }
        }
        is Expr.Fn -> Expr.Fn(e.name, simplify(e.arg))
    }

    fun evaluate(expr: String, vars: Map<String, Double> = emptyMap()): Double =
        eval(parse(expr).getOrThrow(), vars)

    fun evaluateExpr(e: Expr, vars: Map<String, Double> = emptyMap()): Double = eval(e, vars)

    private fun eval(e: Expr, vars: Map<String, Double>): Double = when (e) {
        is Expr.Num -> e.v
        is Expr.Var -> vars[e.name] ?: error("未知变量：${e.name}")
        is Expr.Neg -> -eval(e.v, vars)
        is Expr.Add -> eval(e.l, vars) + eval(e.r, vars)
        is Expr.Sub -> eval(e.l, vars) - eval(e.r, vars)
        is Expr.Mul -> eval(e.l, vars) * eval(e.r, vars)
        is Expr.Div -> eval(e.l, vars) / eval(e.r, vars)
        is Expr.Pow -> eval(e.l, vars).pow(eval(e.r, vars))
        is Expr.Fn -> when (e.name) {
            "sin" -> sin(eval(e.arg, vars))
            "cos" -> cos(eval(e.arg, vars))
            "tan" -> tan(eval(e.arg, vars))
            "sqrt" -> sqrt(eval(e.arg, vars))
            "abs" -> abs(eval(e.arg, vars))
            "ln", "log" -> ln(eval(e.arg, vars))
            "exp" -> exp(eval(e.arg, vars))
            else -> error("不支持的函数：${e.name}")
        }
    }

    fun derivative(expr: String, variable: String = "x"): String =
        diff(simplify(parse(expr).getOrThrow()), variable).let { simplify(it) }.let { render(it) }

    private fun diff(e: Expr, v: String): Expr = when (e) {
        is Expr.Num -> Expr.Num(0.0)
        is Expr.Var -> if (e.name == v) Expr.Num(1.0) else Expr.Num(0.0)
        is Expr.Neg -> Expr.Neg(diff(e.v, v))
        is Expr.Add -> Expr.Add(diff(e.l, v), diff(e.r, v))
        is Expr.Sub -> Expr.Sub(diff(e.l, v), diff(e.r, v))
        is Expr.Mul -> Expr.Add(Expr.Mul(diff(e.l, v), e.r), Expr.Mul(e.l, diff(e.r, v)))
        is Expr.Div -> Expr.Div(
            Expr.Sub(Expr.Mul(diff(e.l, v), e.r), Expr.Mul(e.l, diff(e.r, v))),
            Expr.Pow(e.r, Expr.Num(2.0))
        )
        is Expr.Pow -> {
            if (e.r is Expr.Num) {
                val n = e.r.v
                Expr.Mul(Expr.Num(n), Expr.Mul(Expr.Pow(e.l, Expr.Num(n - 1)), diff(e.l, v)))
            } else {
                error("仅支持常数指数求导；${render(e)} 需 Algebrite/CAS 高级引擎")
            }
        }
        is Expr.Fn -> when (e.name) {
            "sin" -> Expr.Mul(Expr.Fn("cos", e.arg), diff(e.arg, v))
            "cos" -> Expr.Mul(Expr.Neg(Expr.Fn("sin", e.arg)), diff(e.arg, v))
            "exp" -> Expr.Mul(Expr.Fn("exp", e.arg), diff(e.arg, v))
            "ln", "log" -> Expr.Div(diff(e.arg, v), e.arg)
            "sqrt" -> Expr.Div(diff(e.arg, v), Expr.Mul(Expr.Num(2.0), Expr.Fn("sqrt", e.arg)))
            else -> error("不支持的函数求导：${e.name}")
        }
    }

    /** 基础积分：多项式、1/x、sin/cos、exp；其余明确拒绝。 */
    fun integrate(expr: String, variable: String = "x"): String {
        val e = simplify(parse(expr).getOrThrow())
        val r = integral(e, variable)
        return render(simplify(r)) + " + C"
    }

    private fun integral(e: Expr, v: String): Expr = when (e) {
        is Expr.Num -> Expr.Mul(e, Expr.Var(v))
        is Expr.Var -> if (e.name == v) Expr.Mul(Expr.Num(0.5), Expr.Pow(Expr.Var(v), Expr.Num(2.0)))
        else throw IllegalArgumentException("不支持的积分项：${render(e)}")
        is Expr.Add -> Expr.Add(integral(e.l, v), integral(e.r, v))
        is Expr.Sub -> Expr.Sub(integral(e.l, v), integral(e.r, v))
        is Expr.Neg -> Expr.Neg(integral(e.v, v))
        is Expr.Mul -> {
            // 常数 × 单项式
            val c = when {
                e.l is Expr.Num -> e.l.v
                e.r is Expr.Num -> e.r.v
                else -> null
            } ?: throw IllegalArgumentException("不支持的积分项：${render(e)}")
            val rest = if (e.l is Expr.Num) e.r else e.l
            Expr.Mul(Expr.Num(c), integral(rest, v))
        }
        is Expr.Pow -> {
            if (e.l !is Expr.Var || e.l.name != v || e.r !is Expr.Num) {
                throw IllegalArgumentException("不支持的积分项：${render(e)}")
            }
            val n = e.r.v
            if (n == -1.0) Expr.Fn("ln", Expr.Fn("abs", Expr.Var(v)))
            else Expr.Mul(Expr.Num(1.0 / (n + 1.0)), Expr.Pow(Expr.Var(v), Expr.Num(n + 1.0)))
        }
        is Expr.Fn -> when (e.name) {
            "sin" -> if (e.arg == Expr.Var(v)) Expr.Neg(Expr.Fn("cos", Expr.Var(v))) else throw IllegalArgumentException("不支持的积分项：${render(e)}")
            "cos" -> if (e.arg == Expr.Var(v)) Expr.Fn("sin", Expr.Var(v)) else throw IllegalArgumentException("不支持的积分项：${render(e)}")
            "exp" -> if (e.arg == Expr.Var(v)) Expr.Fn("exp", Expr.Var(v)) else throw IllegalArgumentException("不支持的积分项：${render(e)}")
            else -> throw IllegalArgumentException("不支持的积分项：${render(e)}")
        }
        else -> throw IllegalArgumentException("不支持的积分项：${render(e)}")
    }

    fun render(e: Expr): String = when (e) {
        is Expr.Num -> if (e.v == e.v.toLong().toDouble()) e.v.toLong().toString() else "%.6g".format(e.v)
        is Expr.Var -> e.name
        is Expr.Neg -> "-(${render(e.v)})"
        is Expr.Add -> "(${render(e.l)} + ${render(e.r)})"
        is Expr.Sub -> "(${render(e.l)} - ${render(e.r)})"
        is Expr.Mul -> "(${render(e.l)} * ${render(e.r)})"
        is Expr.Div -> "(${render(e.l)} / ${render(e.r)})"
        is Expr.Pow -> "(${render(e.l)} ^ ${render(e.r)})"
        is Expr.Fn -> "${e.name}(${render(e.arg)})"
    }

    /**
     * 运行随 APK 内置的 Algebrite（纯 JS，MIT）：优先 QuickJS 可信运行时；
     * QuickJS 不可用时回退 Rhino。无外网下载，复杂符号化简/求导/积分能力扩展。
     */
    fun runAlgebrite(script: String, context: android.content.Context? = null): String? {
        val ctx = context ?: runtime?.appContext ?: return null
        val lib = runCatching {
            ctx.assets.open("cas/algebrite.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return null
        val code = lib + "\n" + script
        val q = com.shadow.allthings.script.QuickJsBridge.runTrusted(code)
        if (q.ok && q.output.isNotBlank()) return q.output.trim()
        val r = com.shadow.allthings.script.JsRuntime.run(code, 8000)
        return if (r.ok && r.output.isNotBlank()) r.output.trim() else null
    }

    /** 高斯消元解 Ax=b；无解/欠定返回 null，绝不返回示例值。 */
    fun solveLinear(matrix: List<List<Double>>, rhs: List<Double>): List<Double>? {
        val n = matrix.size
        if (n == 0 || matrix.any { it.size != n } || rhs.size != n) return null
        val a = Array(n) { i -> DoubleArray(n + 1) { j -> if (j < n) matrix[i][j] else rhs[i] } }
        for (col in 0 until n) {
            var pivot = col
            for (r in col until n) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-12) return null
            val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            val div = a[col][col]
            for (j in col..n) a[col][j] /= div
            for (r in 0 until n) {
                if (r == col) continue
                val f = a[r][col]
                if (abs(f) < 1e-15) continue
                for (j in col..n) a[r][j] -= f * a[col][j]
            }
        }
        return (0 until n).map { a[it][n] }
    }

    /** 化学方程式配平：H2 + O2 = H2O → 2H2 + O2 = 2H2O。 */
    fun balanceChemistry(equation: String): String? {
        val sides = equation.split('=', '→', '➔').map { it.trim() }
        if (sides.size != 2) return null
        val left = sides[0].split('+').map { it.trim() }.filter { it.isNotEmpty() }
        val right = sides[1].split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (left.isEmpty() || right.isEmpty()) return null
        val species = left + right
        val parsed = species.map { parseFormula(it) ?: return null }
        val elements = parsed.flatMap { it.keys }.distinct()
        if (elements.isEmpty() || species.size > 6) return null
        val n = species.size
        val coeffs = IntArray(n)
        fun check(): Boolean {
            for (el in elements) {
                var l = 0; var r = 0
                for (i in 0 until n) {
                    val c = (parsed[i][el] ?: 0) * coeffs[i]
                    if (i < left.size) l += c else r += c
                }
                if (l != r) return false
            }
            return true
        }
        fun dfs(idx: Int): Boolean {
            if (idx == n) return check()
            for (c in 1..8) {
                coeffs[idx] = c
                if (dfs(idx + 1)) return true
            }
            return false
        }
        if (!dfs(0)) return null
        // 约到最简
        var g = 0
        for (c in coeffs) g = if (g == 0) c else gcd(g, c)
        val finalCoeffs = coeffs.map { it / g }
        val l = left.mapIndexed { i, s -> (if (finalCoeffs[i] == 1) "" else finalCoeffs[i].toString()) + s }.joinToString(" + ")
        val r = right.mapIndexed { i, s -> (if (finalCoeffs[left.size + i] == 1) "" else finalCoeffs[left.size + i].toString()) + s }.joinToString(" + ")
        return "$l = $r"
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    /**
     * 2.0.5：化学式解析支持括号分组（Ca(OH)2 / Al2(SO4)3 / Fe(NO3)3 等），
     * 括号内元素计数按括号下标倍乘，嵌套括号同样生效。
     */
    private fun parseFormula(s: String): Map<String, Int>? {
        val (counts, end) = parseFormulaGroup(s, 0) ?: return null
        return if (end == s.length) counts else null
    }

    private fun parseFormulaGroup(s: String, start: Int): Pair<Map<String, Int>, Int>? {
        val counts = LinkedHashMap<String, Int>()
        var i = start
        while (i < s.length) {
            val c = s[i]
            when {
                c == '(' || c == '[' -> {
                    val close = if (c == '(') ')' else ']'
                    var depth = 1
                    var j = i + 1
                    while (j < s.length && depth > 0) {
                        when (s[j]) {
                            c -> depth++
                            close -> depth--
                        }
                        if (depth == 0) break
                        j++
                    }
                    if (depth != 0) return null
                    val inner = parseFormulaGroup(s, i + 1) ?: return null
                    if (inner.second != j) return null
                    var k = j + 1
                    while (k < s.length && s[k].isDigit()) k++
                    val mult = if (k > j + 1) s.substring(j + 1, k).toIntOrNull() ?: return null else 1
                    inner.first.forEach { (el, n) -> counts[el] = (counts[el] ?: 0) + n * mult }
                    i = k
                }
                c == ')' || c == ']' -> return counts to i
                c.isUpperCase() -> {
                    var j = i + 1
                    while (j < s.length && s[j].isLowerCase()) j++
                    val el = s.substring(i, j)
                    var k = j
                    while (k < s.length && s[k].isDigit()) k++
                    val count = if (k > j) s.substring(j, k).toIntOrNull() ?: return null else 1
                    counts[el] = (counts[el] ?: 0) + count
                    i = k
                }
                else -> return null
            }
        }
        return counts to i
    }
}
