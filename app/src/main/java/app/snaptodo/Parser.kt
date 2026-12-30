package app.snaptodo

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class Type(val label: String) {
    PICKUP("取件"), BILL("账单"), TICKET("票券"), DEADLINE("到期"), EVENT("日程"), OTHER("其他")
}

data class Parsed(
    val type: Type,
    val title: String,
    val code: String? = null,
    val amount: String? = null,
    val due: LocalDateTime? = null,
    /** 只识别到日期、没有具体时间 */
    val dateOnly: Boolean = false,
)

/** 从截图文字里找出要办的事。纯函数，不依赖安卓，规则改动请同步加单元测试。 */
object Parser {
    private data class Found(val at: LocalDateTime, val dateOnly: Boolean, val pos: Int)

    private const val CODE = """(?<![0-9A-Za-z-])(?<!\d:)[A-Za-z]{0,2}\d[0-9A-Za-z]*(?:\s?-\s?[0-9A-Za-z]+)*(?![:0-9])"""
    private val codeRe = Regex(CODE)
    private val codeKeyword = Regex("取件码|取货码|提货码|取餐码|取餐号|取件号|自提码")
    private val codeBeforeVerb = Regex("""凭\s*(?:取件码)?\s*($CODE)[^\n]{0,40}?(?:取件|取货|领取|取快递|取包裹)""")
    private val place = Regex("""[^\s,。;:!、【】\[\]()]{0,14}(?:驿站|快递柜|丰巢柜?|自提点|代收点|自提柜)""")
    private val amountRe = Regex("""¥\s*(\d[\d,]*(?:\.\d{1,2})?)|(\d[\d,]*(?:\.\d{1,2})?)\s*元""")

    private val finished = Regex("还款成功|支付成功|缴费成功|已还清|交易成功")
    private val billKw = Regex("还款日|应还|最低还款|本期账单|待缴|欠费|缴费")
    private val ticketKw = Regex("车次|检票|登机|航班|影院|影城|影厅|入场|取票|候车")
    private val deadlineKw = Regex("有效期至|有效期到|截止|截至|到期|过期|前有效|前使用|前完成")
    private val eventKw = Regex("会议|开会|活动|预约|面试|报名|开始时间|集合|聚餐|门诊|就诊|挂号|复诊|讲座|考试|见面|体检")

    private val fullDate = Regex("""(?<!\d)(20\d{2})\s*[年\-/.]\s*(\d{1,2})\s*[月\-/.]\s*(\d{1,2})(?!\d)\s*日?""")
    private val monthDay = Regex("""(?<![\d年])(\d{1,2})\s*月\s*(\d{1,2})\s*[日号]""")
    private val relative = Regex("今天|今日|今晚|明天|明日|明晚|明早|后天")
    private val weekday = Regex("""(?<!每)(下|本|这)?(?:周|星期)([一二三四五六日天])""")
    private val time = Regex("""(凌晨|早上|上午|中午|下午|傍晚|晚上|晚)?\s*(?<!\d)(\d{1,2})\s*(?::\s*(\d{2})(?!\d)|点\s*(?:(半)|(\d{1,2})\s*分?)?)""")

    fun parse(raw: String, captured: LocalDateTime): Parsed? {
        val text = normalize(raw)
        val dates = findDates(text, captured)

        pickupCode(text)?.let { code ->
            val where = place.find(text)?.value.orEmpty()
            // 只认「…前领取」这类期限，短信时间、到件时间不算
            val limit = dates.filter { "前" in text.substring(it.pos).lineSequence().first().take(25) }.minByOrNull { it.at }
            val verb = if (Regex("取餐").containsMatchIn(text)) "取餐" else "取件"
            return Parsed(Type.PICKUP, listOf(verb, where).filter { it.isNotBlank() }.joinToString(" · "), code,
                due = limit?.at, dateOnly = limit?.dateOnly ?: false)
        }

        val next = dates.minByOrNull { it.at }
        val amount = amountRe.find(text)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }

        if (billKw.containsMatchIn(text) && !finished.containsMatchIn(text) && (amount != null || next != null)) {
            return Parsed(Type.BILL, titleLine(text, billKw), null, amount, next?.at, next?.dateOnly ?: false)
        }
        if (next == null) return null
        if (ticketKw.containsMatchIn(text)) {
            val train = Regex("""(?<![A-Za-z0-9])[GDCKTZ]\d{1,4}(?![0-9A-Za-z])""").find(text)?.value
            val flight = Regex("""(?<![A-Za-z0-9])[A-Z][A-Z0-9]\s?\d{3,4}(?!\d)""").find(text)?.value
            val title = when {
                "航班" in text || "登机" in text -> flight?.let { "航班 $it" }
                train != null -> "火车 $train"
                else -> null
            } ?: titleLine(text, ticketKw)
            return Parsed(Type.TICKET, title, null, null, next.at, next.dateOnly)
        }
        deadlineKw.find(text)?.let { kw ->
            // 有多个日期时，取离「截止」「有效期至」最近的那个
            val d = dates.minByOrNull { kotlin.math.abs(it.pos - kw.range.first) }!!
            return Parsed(Type.DEADLINE, titleLine(text, deadlineKw), null, amount, d.at, d.dateOnly)
        }
        if (eventKw.containsMatchIn(text)) {
            return Parsed(Type.EVENT, titleLine(text, eventKw), null, null, next.at, next.dateOnly)
        }
        return null
    }

    /** 默认提醒时间；返回 null 表示不提醒。 */
    fun defaultReminder(p: Parsed, now: LocalDateTime): LocalDateTime? {
        if (p.type == Type.PICKUP) {
            val today = now.toLocalDate().atTime(18, 0)
            val usual = if (now.isBefore(today)) today else today.plusDays(1)
            val limit = p.due ?: return usual
            // 有领取期限时，提醒必须赶在期限之前
            return listOf(usual, limit.minusHours(2), limit.minusMinutes(30), limit)
                .firstOrNull { it.isAfter(now) && (it.isBefore(limit) || it == limit) }
        }
        val due = p.due ?: return null
        val morning = LocalTime.of(9, 0)
        val choices = when (p.type) {
            Type.BILL, Type.DEADLINE ->
                listOf(due.toLocalDate().minusDays(1).atTime(morning), due.toLocalDate().atTime(morning), due)
            else ->
                if (p.dateOnly) listOf(due.toLocalDate().atTime(morning), due.toLocalDate().atTime(18, 0))
                else listOf(due.minusHours(2), due.minusMinutes(30), due)
        }
        return choices.firstOrNull { it.isAfter(now) }
    }

    private fun normalize(s: String) = buildString {
        for (c in s) append(
            when (c) {
                in '\uFF10'..'\uFF19' -> '0' + (c - '\uFF10') // 全角数字
                in '\uFF21'..'\uFF3A' -> 'A' + (c - '\uFF21') // 全角字母
                '\uFF1A' -> ':'
                '\uFF0D', '\u2014', '\u2013' -> '-'
                '\uFF0C' -> ','
                '\uFFE5' -> '\u00A5'
                '\uFF08' -> '('
                '\uFF09' -> ')'
                else -> c
            }
        )
    }

    private fun pickupCode(text: String): String? {
        fun ok(s: String): String? {
            val code = s.replace(Regex("\\s"), "")
            val phone = Regex("1\\d{10}").matches(code)
            val date = Regex("20\\d{2}-\\d{1,2}-\\d{1,2}").matches(code)
            return code.takeIf { it.length in 2..20 && !phone && !date }
        }
        for (k in codeKeyword.findAll(text)) {
            val tail = text.substring(k.range.last + 1).take(40)
            codeRe.findAll(tail).firstNotNullOfOrNull { ok(it.value) }?.let { return it }
        }
        return codeBeforeVerb.find(text)?.let { ok(it.groupValues[1]) }
    }

    private fun findDates(text: String, captured: LocalDateTime): List<Found> {
        val today = captured.toLocalDate()
        val out = mutableListOf<Found>()

        fun add(date: LocalDate?, m: MatchResult, needTime: Boolean = false, evening: Boolean = false) {
            date ?: return
            val t = timeAfter(text, m.range.last + 1, evening)
            if (t == null && needTime) return
            val at = date.atTime(t ?: LocalTime.of(23, 59))
            if (!at.isBefore(captured)) out += Found(at, t == null, m.range.first)
        }

        fullDate.findAll(text).forEach { m ->
            val (y, mo, d) = m.destructured
            add(date(y.toInt(), mo.toInt(), d.toInt()), m)
        }
        monthDay.findAll(text).forEach { m ->
            val (mo, d) = m.destructured
            var day = date(today.year, mo.toInt(), d.toInt())
            // 年底截到「1月3日」，指的是明年
            if (day != null && ChronoUnit.DAYS.between(day, today) > 180) day = date(today.year + 1, mo.toInt(), d.toInt())
            add(day, m)
        }
        relative.findAll(text).forEach { m ->
            val plus = when (m.value) { "今天", "今日", "今晚" -> 0L; "后天" -> 2L; else -> 1L }
            add(today.plusDays(plus), m, needTime = true, evening = m.value.endsWith("晚"))
        }
        weekday.findAll(text).forEach { m ->
            val dow = DayOfWeek.of("一二三四五六日".indexOf(m.groupValues[2].replace("天", "日")) + 1)
            val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val day = when (m.groupValues[1]) {
                "下" -> monday.plusWeeks(1).with(TemporalAdjusters.nextOrSame(dow))
                "本", "这" -> monday.with(TemporalAdjusters.nextOrSame(dow))
                else -> today.with(TemporalAdjusters.nextOrSame(dow))
            }
            // 「12月31日 周四 14:30」已由日期处理，别再算一次
            val before = text.substring(0, m.range.first).takeLast(8)
            if (!Regex("""\d\s*[日号]?\s*[(]?\s*$""").containsMatchIn(before)) add(day, m, needTime = true)
        }
        return out
    }

    private fun date(y: Int, m: Int, d: Int) = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    /** 时间必须紧跟在日期后面，避免把状态栏时钟当成日程时间。 */
    private fun timeAfter(text: String, from: Int, evening: Boolean): LocalTime? {
        val m = time.find(text.substring(from).take(18)) ?: return null
        var h = m.groupValues[2].toInt()
        val min = when {
            m.groupValues[3].isNotEmpty() -> m.groupValues[3].toInt()
            m.groupValues[4].isNotEmpty() -> 30
            m.groupValues[5].isNotEmpty() -> m.groupValues[5].toInt()
            else -> 0
        }
        val part = m.groupValues[1]
        val pm = part in listOf("下午", "傍晚", "晚上", "晚") || (part.isEmpty() && evening)
        if (pm && h in 1..11) h += 12
        if (part == "中午" && h in 1..2) h += 12
        return runCatching { LocalTime.of(h, min) }.getOrNull()
    }

    private fun titleLine(text: String, kw: Regex): String =
        (text.lines().firstOrNull { kw.containsMatchIn(it) } ?: text.lines().first())
            .trim().replace(Regex("\\s+"), " ").take(40)
}
