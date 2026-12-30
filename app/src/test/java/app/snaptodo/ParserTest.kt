package app.snaptodo

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParserTest {
    // 2026-12-30 是周三
    private val now = LocalDateTime.of(2026, 12, 30, 10, 0)
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = LocalDateTime.of(y, m, d, h, min)
    private fun p(s: String) = Parser.parse(s, now)

    @Test fun pickupAfterKeyword() {
        val r = p("10:21\n【菜鸟驿站】您的包裹已到阳光小区菜鸟驿站,取件码:3-2-4018,电话13800001111")!!
        assertEquals(Type.PICKUP, r.type); assertEquals("3-2-4018", r.code)
    }
    @Test fun pickupDeadlineMovesReminder() {
        val evening = now.withHour(18).withMinute(33)
        val r = Parser.parse("取件码：3-2-4018\n请于今日21:00前领取", evening)!!
        assertEquals(at(2026, 12, 30, 21, 0), r.due)
        assertEquals(at(2026, 12, 30, 19, 0), Parser.defaultReminder(r, evening))
    }
    @Test fun pickupIgnoresArrivalTime() = assertNull(p("今天 18:20 已到达\n取件码 88213047")!!.due)
    @Test fun pickupOnNextLine() = assertEquals("88213047", p("丰巢快递柜\n取件码\n88213047")!!.code)
    @Test fun pickupSkipsPhone() = assertEquals("A12-305", p("取件码\n13800001111\nA12-305")!!.code)
    @Test fun pickupByPing() = assertEquals("12-3-4567", p("请凭12-3-4567到东门驿站取件")!!.code)
    @Test fun fullWidth() = assertEquals("3-2-4018", p("取件码：３－２－４０１８")!!.code)
    @Test fun mealNumber() = assertEquals("A023", p("取餐号 A023 请到前台")!!.code)

    @Test fun eventWithTime() {
        val r = p("9:41\n项目会议\n12月31日(周四) 下午3点半\n地点 A座")!!
        assertEquals(Type.EVENT, r.type); assertEquals(at(2026, 12, 31, 15, 30), r.due)
    }
    @Test fun nextYear() = assertEquals(at(2027, 1, 3, 9, 0), p("门诊预约 1月3日 09:00")!!.due)
    @Test fun tomorrow() = assertEquals(at(2026, 12, 31, 15, 0), p("明天下午3点开会")!!.due)
    @Test fun tomorrowNight() = assertEquals(at(2026, 12, 31, 20, 0), p("明晚8点聚餐")!!.due)
    @Test fun bareWeekday() = assertEquals(at(2027, 1, 1, 14, 0), p("周五14:00面试")!!.due)
    @Test fun nextWeek() = assertEquals(at(2027, 1, 4, 10, 0), p("下周一上午10点体检")!!.due)

    @Test fun train() {
        val r = p("车次 G1234\n2026年12月31日 08:15开\n检票口 B12")!!
        assertEquals("火车 G1234", r.title); assertEquals(at(2026, 12, 31, 8, 15), r.due)
    }
    @Test fun bill() {
        val r = p("本期账单\n应还金额 ¥1,234.56\n还款日 1月8日")!!
        assertEquals(Type.BILL, r.type); assertEquals("1,234.56", r.amount); assertEquals(true, r.dateOnly)
    }
    @Test fun deadlineUsesNearestDate() {
        val r = p("优惠券\n2027-01-01 起可用\n有效期至 2027-01-15")!!
        assertEquals(Type.DEADLINE, r.type); assertEquals(15, r.due!!.dayOfMonth)
    }

    @Test fun ignoresVerificationCode() = assertNull(p("您的验证码为 482913,5分钟内有效"))
    @Test fun ignoresPaid() = assertNull(p("还款成功 ¥1234.56"))
    @Test fun ignoresPast() = assertNull(p("项目会议 12月1日 14:00"))
    @Test fun ignoresChatClock() = assertNull(p("14:30\n今天天气不错\n哈哈"))
    @Test fun ignoresRepeating() = assertNull(p("活动每周五14:00"))
    @Test fun badDateDoesNotCrash() = assertNull(p("会议 13月45日 99:99"))

    @Test fun reminders() {
        assertEquals(at(2026, 12, 30, 18, 0), Parser.defaultReminder(Parsed(Type.PICKUP, ""), now))
        assertEquals(at(2026, 12, 31, 18, 0), Parser.defaultReminder(Parsed(Type.PICKUP, ""), now.withHour(19)))
        assertEquals(at(2026, 12, 31, 13, 0),
            Parser.defaultReminder(Parsed(Type.EVENT, "", due = at(2026, 12, 31, 15, 0)), now))
        assertEquals(at(2026, 12, 30, 10, 30),
            Parser.defaultReminder(Parsed(Type.EVENT, "", due = at(2026, 12, 30, 11, 0)), now))
        assertNull(Parser.defaultReminder(Parsed(Type.OTHER, ""), now))
    }
}
