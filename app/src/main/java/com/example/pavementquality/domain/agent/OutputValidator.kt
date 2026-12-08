package com.example.pavementquality.domain.agent

/**
 * Resultado da validação estruturada da saída JSON do motor de decisão.
 */
sealed class ValidationResult {
    data class Valid(val toolCall: ToolCall) : ValidationResult()
    data class Invalid(val error: String, val rawOutput: String) : ValidationResult()
}

data class ValidatorMetrics(
    val totalValidated: Long,
    val validCount: Long,
    val invalidCount: Long
) {
    val invalidRate: Double
        get() = if (totalValidated > 0L) invalidCount.toDouble() / totalValidated.toDouble() else 0.0
}

/**
 * Validador estrito de chamadas de ferramenta JSON (Capacidade 8 / Decisão 6.6).
 *
 * - Extrai o primeiro objeto JSON balanceado mesmo quando cercado por texto livre ou blocos markdown.
 * - Valida nomes de ferramentas, tipos, intervalos numéricos e obrigatoriedade de parâmetros.
 * - Nunca propaga exceção ao chamador.
 * - Contabiliza taxa de saídas inválidas para auditoria da Seção 10.3 (>= 100 decisões).
 */
class OutputValidator {

    private var totalValidated: Long = 0L
    private var validCount: Long = 0L
    private var invalidCount: Long = 0L

    @Synchronized
    fun validate(rawOutput: String?): ValidationResult {
        totalValidated++
        if (rawOutput.isNullOrBlank()) {
            invalidCount++
            return ValidationResult.Invalid("Saída vazia ou nula", rawOutput ?: "")
        }

        val extractedJson = extractFirstJsonObject(rawOutput)
        if (extractedJson == null) {
            invalidCount++
            return ValidationResult.Invalid("Nenhum objeto JSON balanceado encontrado", rawOutput)
        }

        val fields = parseFlatJsonObject(extractedJson)
        if (fields == null) {
            invalidCount++
            return ValidationResult.Invalid("JSON sintaticamente malformado", rawOutput)
        }

        val toolName = fields["tool"] as? String
        val tool = AgentTool.fromToolName(toolName)
        if (tool == null) {
            invalidCount++
            return ValidationResult.Invalid("Ferramenta desconhecida ou ausente: '$toolName'", rawOutput)
        }

        val confNum = (fields["confidence"] as? Number)?.toDouble()
        if (confNum == null || confNum.isNaN() || confNum.isInfinite() || confNum < 0.0 || confNum > 1.0) {
            invalidCount++
            return ValidationResult.Invalid("Campo 'confidence' ausente ou fora de [0, 1]: ${fields["confidence"]}", rawOutput)
        }

        val reason = (fields["reason"] as? String)?.trim()
        if (reason.isNullOrEmpty()) {
            invalidCount++
            return ValidationResult.Invalid("Campo 'reason' ausente ou vazio", rawOutput)
        }

        var severity: String? = null
        var targetPeriodMs: Long? = null

        when (tool) {
            AgentTool.EMIT_POTHOLE_ALERT -> {
                val sev = (fields["severity"] as? String)?.trim()?.uppercase()
                if (sev == null || sev !in AgentToolCatalog.VALID_SEVERITIES) {
                    invalidCount++
                    return ValidationResult.Invalid("Campo 'severity' inválido para alerta: '${fields["severity"]}'", rawOutput)
                }
                severity = sev
            }
            AgentTool.RECONFIGURE_SAMPLING -> {
                val period = (fields["target_period_ms"] as? Number)?.toLong()
                if (period == null || period !in AgentToolCatalog.VALID_PERIODS_MS) {
                    invalidCount++
                    return ValidationResult.Invalid("Campo 'target_period_ms' inválido: '${fields["target_period_ms"]}'", rawOutput)
                }
                targetPeriodMs = period
            }
            AgentTool.KEEP_NORMAL_MONITORING,
            AgentTool.ABSTAIN_INSUFFICIENT_EVIDENCE -> Unit
        }

        validCount++
        return ValidationResult.Valid(
            ToolCall(
                tool = tool,
                confidence = confNum,
                reason = reason,
                severity = severity,
                targetPeriodMs = targetPeriodMs,
                rawJson = extractedJson
            )
        )
    }

    @Synchronized
    fun metrics(): ValidatorMetrics = ValidatorMetrics(totalValidated, validCount, invalidCount)

    @Synchronized
    fun resetMetrics() {
        totalValidated = 0L
        validCount = 0L
        invalidCount = 0L
    }

    companion object {
        /**
         * Extrai o primeiro bloco `{ ... }` balanceado respeitando strings com escape.
         */
        fun extractFirstJsonObject(text: String): String? {
            var start = -1
            var depth = 0
            var inString = false
            var escaped = false

            for (i in text.indices) {
                val ch = text[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> if (start >= 0) inString = true
                    '{' -> {
                        if (start < 0) start = i
                        depth++
                    }
                    '}' -> {
                        if (start >= 0) {
                            depth--
                            if (depth == 0) {
                                return text.substring(start, i + 1)
                            }
                        }
                    }
                }
            }
            return null
        }

        /**
         * Parser rigoroso e sem dependências externas para objetos JSON planos de chamada de ferramenta.
         * Suporta strings (com escape), números (Int/Long/Double), booleanos e null.
         */
        fun parseFlatJsonObject(json: String): Map<String, Any?>? {
            val s = json.trim()
            if (s.length < 2 || s.first() != '{' || s.last() != '}') return null

            val result = LinkedHashMap<String, Any?>()
            var i = 1
            val end = s.length - 1

            fun skipWs() {
                while (i < end && s[i].isWhitespace()) i++
            }

            fun readString(): String? {
                if (i >= end || s[i] != '"') return null
                i++
                val sb = StringBuilder()
                while (i < end) {
                    val ch = s[i++]
                    if (ch == '\\') {
                        if (i >= end) return null
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> sb.append(esc)
                        }
                    } else if (ch == '"') {
                        return sb.toString()
                    } else {
                        sb.append(ch)
                    }
                }
                return null
            }

            skipWs()
            if (i == end) return result // objeto vazio {}

            while (i < end) {
                skipWs()
                val key = readString() ?: return null
                skipWs()
                if (i >= end || s[i] != ':') return null
                i++
                skipWs()
                if (i >= end) return null

                val value: Any? = when (s[i]) {
                    '"' -> readString() ?: return null
                    't' -> {
                        if (s.startsWith("true", i)) { i += 4; true } else return null
                    }
                    'f' -> {
                        if (s.startsWith("false", i)) { i += 5; false } else return null
                    }
                    'n' -> {
                        if (s.startsWith("null", i)) { i += 4; null } else return null
                    }
                    '-', in '0'..'9' -> {
                        val numStart = i
                        while (i < end && (s[i].isDigit() || s[i] in "+-.eE")) i++
                        val token = s.substring(numStart, i)
                        if (token.contains('.') || token.contains('e') || token.contains('E')) {
                            token.toDoubleOrNull() ?: return null
                        } else {
                            token.toLongOrNull() ?: token.toDoubleOrNull() ?: return null
                        }
                    }
                    else -> return null
                }

                result[key] = value
                skipWs()
                if (i == end) break
                if (s[i] != ',') return null
                i++
                skipWs()
                if (i >= end) return null // vírgula pendurada inválida
            }

            return result
        }
    }
}
