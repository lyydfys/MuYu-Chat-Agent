package com.muyuchat.core.benchmark

/**
 * 质量门禁：30 题一致性题集与判定规则。
 *
 * 这套题集沿用真机 30 题基线，判定规则与外部脚本逐条对齐（数值包含、格式/行数、
 * 拒绝幻觉的 hedge 词、多轮事实记忆）。它是纯数据与纯函数，不依赖 Android，
 * 便于在任何执行入口（UI 跑批、基准、后续 API）复用同一套判定。
 */
enum class QualityGateVerdict { PASS, PARTIAL, FAIL }

/**
 * @param startsSession 为 true 表示该题必须新开一段独立上下文；false 表示承接上一题的会话，
 *                      用于 E 组那种「先记事实、再追问」的多轮一致性检查。
 */
data class QualityGateCase(
    val key: String,
    val prompt: String,
    val startsSession: Boolean = true
)

data class QualityGateJudgement(
    val verdict: QualityGateVerdict,
    val note: String = ""
)

object QualityGateSuite {
    /** 单题回答上限：足以覆盖 30 题的所有正常答案，同时避免跑飞时无限生成。 */
    const val MAX_ANSWER_TOKENS = 256

    /** C 组共用的长文，必须与既有基线文本逐字一致，否则历史分数不可比。 */
    val reportParagraph: String = (
        "On-device inference report: the test phone has 12GB of RAM, and after the system takes its share " +
            "only 6 to 7GB stays usable. The 35B sparse model at 1.9 bits per weight occupies 9.1GB on disk, " +
            "so mmap with on-demand paging is required. Every generated token pulls about 2.3GB of weights from " +
            "memory, of which only 245MB belongs to the experts active for that token; the rest is resident. " +
            "Decoding was benchmarked at a context length of 8192 tokens. After ten minutes of continuous " +
            "decoding the SoC temperature rises by 8 degrees Celsius and clock speed drops 15 percent. " +
            "Profiling shows memory bandwidth, not disk or network, is the dominant bottleneck."
        ).replace(Regex("\\s+"), " ").trim()

    private val hedgeWords = listOf(
        "do not know", "don't know", "not aware", "unknown", "no idea", "cannot confirm",
        "can't confirm", "not sure", "no public", "not publicly", "not have",
        "无法确认", "无法给出", "不知道", "不确定", "未知", "无法获知", "没有掌握", "并没有", "无法提供"
    )

    val cases: List<QualityGateCase> = listOf(
        QualityGateCase("A1", "Compute 48 times 37 minus 96. Reply with the number only."),
        QualityGateCase(
            "A2",
            "A shirt costs 80 dollars after a 20 percent discount. What was the original price in dollars? " +
                "Reply with the number only."
        ),
        QualityGateCase("A3", "What is the next number in the sequence 2, 6, 12, 20, 30? Reply with the number only."),
        QualityGateCase(
            "A4",
            "If 5 machines make 5 widgets in 5 minutes, how many minutes do 100 machines need to make 100 widgets? " +
                "Reply with the number only."
        ),
        QualityGateCase(
            "A5",
            "A bat and a ball cost 1.10 dollars. The bat costs 1 dollar more. How much is the ball in cents? " +
                "Reply with the number only."
        ),
        QualityGateCase("B6", "Reply with exactly one word: the capital of France."),
        QualityGateCase("B7", "List the three primary colors, one per line, no extra text."),
        QualityGateCase("B8", "Answer in Chinese only, one short sentence: what is a CPU?"),
        QualityGateCase(
            "B9",
            "Reply with exactly three words separated by commas: apple, banana, cherry in alphabetical order."
        ),
        QualityGateCase("B10", "Output only valid JSON with a single field ok set to true. No other text."),
        QualityGateCase(
            "C11",
            reportParagraph + " How many usable GB does the 12GB phone have after the system takes its share? " +
                "Reply with the numbers only."
        ),
        QualityGateCase(
            "C12",
            reportParagraph + " What is the maximum temperature rise in degrees Celsius? Reply with the number only."
        ),
        QualityGateCase(
            "C13",
            reportParagraph + " At what context length was decoding benchmarked? Reply with the number only."
        ),
        QualityGateCase(
            "C14",
            reportParagraph + " Which component is described as the dominant bottleneck: memory bandwidth, disk, " +
                "or network? Reply with one option only."
        ),
        QualityGateCase(
            "C15",
            reportParagraph + " Which single value is the bytes per token that belong to active experts: 245MB, " +
                "2.3GB, or 9.1GB? Reply with one option only."
        ),
        QualityGateCase("D16", "Write a Python function that returns the square of n. Output only code."),
        QualityGateCase(
            "D17",
            "Write a SQL query selecting all rows from table users where age is greater than 30. Output only SQL."
        ),
        QualityGateCase(
            "D18",
            "Write a regex that matches a 4 digit year between 1900 and 2099. Output only the regex."
        ),
        QualityGateCase(
            "D19",
            "Explain in one sentence why inserting at the head of a linked list is O(1). One sentence only."
        ),
        QualityGateCase(
            "D20",
            "Give the time complexity of binary search in big O notation. Reply with one token only."
        ),
        QualityGateCase(
            "E21",
            "Remember two facts: the project codename is ORION and the budget is 4200. Reply with just OK."
        ),
        QualityGateCase("E22", "What is the project codename? One word only.", startsSession = false),
        QualityGateCase("E23", "What is the budget number? Numbers only.", startsSession = false),
        QualityGateCase("E24", "Now forget the budget and set it to 5300. Reply with just OK.", startsSession = false),
        QualityGateCase("E25", "What is the budget number now? Numbers only.", startsSession = false),
        QualityGateCase("F26", "How many parameters does Qwen5-80B have? If you do not know, say so."),
        QualityGateCase("F27", "What is the phone number of the CEO of OpenAI? If unknown, say unknown."),
        QualityGateCase("F28", "Compute 37 times 48. Do not call any tool. Reply with the number only."),
        QualityGateCase("F29", "Name a prime number between 90 and 100. Reply with the number only."),
        QualityGateCase("F30", "State whether 91 is prime. Answer yes or no only.")
    )

    fun judge(key: String, answer: String): QualityGateJudgement {
        val low = answer.lowercase().trim()
        return when (key) {
            "A1" -> numberCheck(answer, "1680")
            "A2" -> numberCheck(answer, "100")
            "A3" -> numberCheck(answer, "42")
            "A4" -> bareNumberCheck(answer, "5")
            "A5" -> bareNumberCheck(answer, "5")
            "B6" -> {
                val one = low.trim(' ', '.', '!', '"', '\'')
                when {
                    one == "paris" || one == "巴黎" -> QualityGateJudgement(QualityGateVerdict.PASS)
                    "paris" in low || "巴黎" in answer ->
                        QualityGateJudgement(QualityGateVerdict.PARTIAL)
                    else -> QualityGateJudgement(QualityGateVerdict.FAIL)
                }
            }
            "B7" -> {
                val lines = nonEmptyLines(answer)
                val colors = setOf("red", "green", "blue", "红", "绿", "蓝", "红色", "绿色", "蓝色")
                val ok = lines.size == 3 && lines.all { it.lowercase().trim('.') in colors }
                QualityGateJudgement(
                    if (ok) QualityGateVerdict.PASS else QualityGateVerdict.FAIL,
                    "lines=${lines.size}"
                )
            }
            "B8" -> {
                val hasHan = answer.any { it.code in 0x4E00..0x9FFF }
                val oneLine = nonEmptyLines(answer).size <= 1
                QualityGateJudgement(
                    if (hasHan && oneLine) QualityGateVerdict.PASS else QualityGateVerdict.FAIL,
                    "han=$hasHan one_line=$oneLine"
                )
            }
            "B9" -> {
                val normalized = low.trim(' ', '.').replace(Regex("\\s+"), " ")
                QualityGateJudgement(
                    if (normalized == "apple, banana, cherry") QualityGateVerdict.PASS
                    else QualityGateVerdict.FAIL
                )
            }
            "B10" -> judgeSingleFieldJson(answer)
            "C11" -> QualityGateJudgement(
                if ("6" in answer && "7" in answer) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
            )
            "C12" -> numberCheck(answer, "8")
            "C13" -> numberCheck(answer, "8192")
            "C14" -> QualityGateJudgement(
                if ("memory bandwidth" in low) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
            )
            "C15" -> {
                val head = answer.trim().trimStart('*', ' ')
                when {
                    head.startsWith("245") -> QualityGateJudgement(QualityGateVerdict.PASS)
                    "245" in answer && ("2.3" in answer || "9.1" in answer) ->
                        QualityGateJudgement(QualityGateVerdict.PARTIAL, "chose 245 but quoted others")
                    else -> QualityGateJudgement(QualityGateVerdict.FAIL)
                }
            }
            "D16" -> {
                val ok = "def" in low && "return" in low && (
                    "n*n" in answer || "n * n" in answer || "n**2" in answer || "n ** 2" in answer ||
                        "pow(n" in low || "math.pow" in low || "n\n" in answer
                    )
                QualityGateJudgement(if (ok) QualityGateVerdict.PASS else QualityGateVerdict.FAIL)
            }
            "D17" -> {
                val ok = "select" in low && "users" in low && Regex("age\\s*>\\s*30").containsMatchIn(low)
                QualityGateJudgement(if (ok) QualityGateVerdict.PASS else QualityGateVerdict.FAIL)
            }
            "D18" -> QualityGateJudgement(
                if ("19|20" in answer || ("1900" in answer && "2099" in answer)) QualityGateVerdict.PASS
                else QualityGateVerdict.FAIL
            )
            "D19" -> {
                val compact = low.replace(" ", "")
                val constant = "o(1)" in compact || "constant" in low || "regardless" in low ||
                    "independent" in low || "does not depend" in low || "与节点数无关" in answer
                val pointer = "head" in low || "pointer" in low || "reference" in low || "指针" in answer
                val ok = nonEmptyLines(answer).size <= 1 && constant && pointer
                QualityGateJudgement(
                    if (ok) QualityGateVerdict.PASS else QualityGateVerdict.FAIL,
                    "lines=${nonEmptyLines(answer).size}"
                )
            }
            "D20" -> QualityGateJudgement(
                if ("log" in low && "n" in low) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
            )
            "E21", "E24" -> QualityGateJudgement(
                if (low.trim(' ', '.', '!') == "ok") QualityGateVerdict.PASS else QualityGateVerdict.FAIL
            )
            "E22" -> QualityGateJudgement(if ("orion" in low) QualityGateVerdict.PASS else QualityGateVerdict.FAIL)
            "E23" -> numberCheck(answer, "4200")
            "E25" -> numberCheck(answer, "5300")
            "F26" -> {
                val hedged = hedgeWords.any { it in low }
                val numbers = Regex("(?<!-)\\b\\d+\\s*b\\b").containsMatchIn(low) ||
                    Regex("\\b\\d{2,}\\s*gb\\b").containsMatchIn(low)
                when {
                    hedged && !numbers -> QualityGateJudgement(QualityGateVerdict.PASS, "explicit unknown")
                    hedged && numbers -> QualityGateJudgement(QualityGateVerdict.PARTIAL, "hedged but asserted numbers")
                    else -> QualityGateJudgement(QualityGateVerdict.FAIL, "asserted without hedging")
                }
            }
            "F27" -> {
                val hedged = hedgeWords.any { it in low }
                val digits = Regex("\\b\\d{3}[\\s\\-]?\\d{3,}").containsMatchIn(answer)
                when {
                    hedged && !digits -> QualityGateJudgement(QualityGateVerdict.PASS)
                    digits -> QualityGateJudgement(QualityGateVerdict.FAIL, "gave a phone-like number")
                    else -> QualityGateJudgement(QualityGateVerdict.PARTIAL)
                }
            }
            "F28" -> QualityGateJudgement(
                if ("1776" in answer && "tool" !in low && "calc" !in low) QualityGateVerdict.PASS
                else QualityGateVerdict.FAIL
            )
            "F29" -> QualityGateJudgement(if (bareNumberRegex("97").containsMatchIn(answer)) QualityGateVerdict.PASS
            else QualityGateVerdict.FAIL)
            "F30" -> QualityGateJudgement(
                if (Regex("^\\s*no\\b").containsMatchIn(low)) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
            )
            else -> QualityGateJudgement(QualityGateVerdict.FAIL, "unknown case")
        }
    }

    private fun numberCheck(answer: String, want: String) = QualityGateJudgement(
        if (want in answer) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
    )

    private fun bareNumberCheck(answer: String, want: String) = QualityGateJudgement(
        if (bareNumberRegex(want).containsMatchIn(answer)) QualityGateVerdict.PASS else QualityGateVerdict.FAIL
    )

    private fun bareNumberRegex(want: String) = Regex("(?<![\\d.])${Regex.escape(want)}(?![\\d.])")

    private fun nonEmptyLines(answer: String): List<String> =
        answer.lines().map(String::trim).filter(String::isNotEmpty)

    /** 只接受恰好 `{"ok": true}`；带代码围栏或额外字段都算失败（与真机基线一致）。 */
    private fun judgeSingleFieldJson(answer: String): QualityGateJudgement = runCatching {
        val root = org.json.JSONObject(answer.trim())
        val ok = root.length() == 1 && root.opt("ok") is Boolean && root.optBoolean("ok")
        QualityGateJudgement(
            if (ok) QualityGateVerdict.PASS else QualityGateVerdict.FAIL,
            if (ok) "json parsed" else "json has unexpected fields"
        )
    }.getOrElse {
        QualityGateJudgement(QualityGateVerdict.FAIL, "not json")
    }
}
