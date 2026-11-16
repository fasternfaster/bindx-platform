package org.bindx.chat.tools

import com.ezylang.evalex.EvaluationException
import com.ezylang.evalex.Expression
import com.ezylang.evalex.config.ExpressionConfiguration
import com.ezylang.evalex.parser.ParseException
import java.math.BigDecimal

/**
 * One math expression, evaluated by EvalEx. Arithmetic, powers, roots, trigonometry,
 * logarithms, factorial, rounding, and scientific notation. SIN, COS, and TAN take degrees.
 * SINR, COSR, and TANR take radians. Constants are PI and E.
 * No variables are supplied, so a name or an assignment fails. A result that is not a
 * number or a boolean is refused.
 */
internal object CalculatorTool {
    private val configuration: ExpressionConfiguration = ExpressionConfiguration.defaultConfiguration()

    fun run(expression: String): Result<String> {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Not a math expression."))
        }
        return try {
            val value = Expression(trimmed, configuration).evaluate()
            when {
                value.isNumberValue -> Result.success(format(value.numberValue))
                value.isBooleanValue -> Result.success(value.booleanValue.toString())
                else -> Result.failure(IllegalArgumentException("The calculator returns a number or true or false."))
            }
        } catch (e: ParseException) {
            Result.failure(IllegalArgumentException(reason(e)))
        } catch (e: EvaluationException) {
            Result.failure(IllegalArgumentException(reason(e)))
        }
    }

    private fun format(value: BigDecimal): String {
        val plain = value.stripTrailingZeros().toPlainString()
        return if (plain == "-0") "0" else plain
    }

    private fun reason(error: Exception): String {
        val text = error.message?.trim().orEmpty()
        return text.ifEmpty { "Not a math expression." }
    }
}
