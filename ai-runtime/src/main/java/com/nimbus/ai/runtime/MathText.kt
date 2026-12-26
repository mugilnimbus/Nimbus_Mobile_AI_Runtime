package com.nimbus.ai.runtime

private val symbols = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε", "theta" to "θ", "lambda" to "λ", "mu" to "μ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "phi" to "φ", "omega" to "ω", "Delta" to "Δ", "Sigma" to "Σ", "Omega" to "Ω",
    "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "neq" to "≠", "ne" to "≠", "approx" to "≈",
    "infty" to "∞", "sum" to "∑", "prod" to "∏", "int" to "∫", "to" to "→", "rightarrow" to "→", "Rightarrow" to "⇒", "implies" to "⇒", "in" to "∈", "degree" to "°", "circ" to "°",
    "ldots" to "…", "dots" to "…", "cdots" to "…", "left" to "", "right" to "", "quad" to " ", "qquad" to " "
)
private const val SUBSCRIPTS = "₀₁₂₃₄₅₆₇₈₉"
private const val SUPERSCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹"
private val code = Regex("`[^`]*`")
/** A price such as "$5 and $6" is not math: a closing sign has no space before it and no digit after it. */
private val math = Regex("""\$\$(.+?)\$\$|\\\((.+?)\\\)|\\\[(.+?)\\\]|(?<![\\$])\$(?=\S)([^$\n]*?[^\s$\\])\$(?!\d)""", RegexOption.DOT_MATCHES_ALL)
private val wrapped = Regex("""\\(?:mathbf|mathrm|mathit|mathsf|text|textbf|textit|operatorname|boxed|bar|vec|hat)\{([^{}]*)\}""")
private val fraction = Regex("""\\[dt]?frac\{([^{}]*)\}\{([^{}]*)\}""")
private val root = Regex("""\\sqrt\{([^{}]*)\}""")
private val command = Regex("""\\([A-Za-z]+)""")

/** The formulas that a model writes in LaTeX, as plain text. Code and text outside a formula stay as they are. */
fun readableMathText(source: String): String {
    if ('$' !in source && '\\' !in source) return source
    val out = StringBuilder()
    var at = 0
    code.findAll(source).forEach { part ->
        out.append(withoutLatex(source.substring(at, part.range.first))).append(part.value)
        at = part.range.last + 1
    }
    return out.append(withoutLatex(source.substring(at))).toString()
}

private fun withoutLatex(text: String): String =
    math.replace(text) { found -> formula(found.groupValues.drop(1).first(String::isNotEmpty)) }

private fun formula(latex: String): String {
    var text = latex
    // From the inside to the outside, a few levels deep.
    repeat(4) {
        text = wrapped.replace(text) { it.groupValues[1] }
        text = fraction.replace(text) { "${group(it.groupValues[1])}/${group(it.groupValues[2])}" }
        text = root.replace(text) { "√${group(it.groupValues[1])}" }
    }
    text = command.replace(text) { symbols[it.groupValues[1]] ?: it.value }
    text = text.replace("\\,", " ").replace("\\;", " ").replace("\\!", "").replace("\\%", "%").replace("\\$", "$").replace("\\\\", "\n")
    text = digits(text, '_', SUBSCRIPTS)
    text = digits(text, '^', SUPERSCRIPTS)
    return text.trim()
}

private fun group(part: String): String = part.trim().let { if (it.length > 1 && it.any { c -> !c.isLetterOrDigit() && c != '.' && c != ',' }) "($it)" else it }

private fun digits(text: String, mark: Char, shapes: String): String =
    Regex("\\$mark(?:\\{([0-9]+)\\}|([0-9]))").replace(text) { found -> (found.groupValues[1] + found.groupValues[2]).map { shapes[it - '0'] }.joinToString("") }
