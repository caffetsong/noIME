package com.kingzcheung.xime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 剪贴板自动分类（群友 12-13：工号、QQ 邮箱都进了「电话」）。电话按号码格式和位数认，邮箱只进「邮箱」，
 * 工号、日期、单号、带数字的文字不算电话。
 */
class ClipboardCategoryTest {
    private fun phone(text: String) = clipboardTextMatches(text, ClipboardFilter.PHONE)
    private fun email(text: String) = clipboardTextMatches(text, ClipboardFilter.EMAIL)
    private fun address(text: String) = clipboardTextMatches(text, ClipboardFilter.ADDRESS)

    @Test fun chineseMobileNumbersArePhones() {
        listOf(
            "13812345678", "138 1234 5678", "138-1234-5678", "+86 13812345678", "+8613812345678",
            "008613812345678", "电话：13812345678", "张三13812345678", "手机 19912345678，明天打给我",
            "Tel: 15012345678.",
        ).forEach { assertTrue(it, phone(it)) }
    }

    @Test fun chineseLandlinesAndServiceNumbersArePhones() {
        listOf(
            "010-62345678", "021-23456789", "0755-2345678", "0755-23456789", "(010) 62345678", "（0571）87654321",
            "01062345678", "02123456789", "010-62345678转123", "+86 010-62345678", "+86 10 62345678",
            "400-123-4567", "4001234567", "800 123 4567", "客服电话 400-820-8820",
        ).forEach { assertTrue(it, phone(it)) }
    }

    @Test fun japaneseAndInternationalNumbersArePhones() {
        listOf(
            "090-1234-5678", "08012345678", "070 1234 5678", "03-1234-5678", "06-6123-4567", "0123-45-6789",
            "+81 90-1234-5678", "+1 (415) 555-2671", "+44 20 7946 0958",
        ).forEach { assertTrue(it, phone(it)) }
    }

    @Test fun emailsAreNotPhones() {
        listOf(
            "1234569016@qq.com", "8613812345678@163.com", "13812345678@139.com", "邮箱：1234569016@qq.com",
            "user.2024012345@company.cn", "zhang_13812345678@example.org",
        ).forEach {
            assertFalse(it, phone(it))
            assertTrue(it, email(it))
        }
    }

    @Test fun workIdsDatesAndCodesAreNotPhones() {
        listOf(
            // 工号、学号、QQ 号
            "2024012345", "20240112345", "2024.0112345", "2024.12345678", "工号 2024012345", "学号：202401234567",
            "1234569016",
            // 日期、时间、时间戳
            "2024.12.13", "2024-12-13", "2024/12/13", "20241213", "2024年12月13日 14:23", "13/12/2024", "02-12-2024",
            "1702473600", "1702473600123",
            // 单号、身份证、银行卡、版本号、金额、验证码
            "SF1234567890123", "YT2468013579246", "110101199003071234", "6222 0212 3456 7890", "6222021234567890123",
            "v1.16.11", "1.15.109", "¥13812.50", "13,812,345.67", "验证码 482913",
            // 带数字的文字
            "订单 2024121300012345 已发货", "第 13812345678901 号", "房间 1203，密码 20240101",
            "No.13812345678", "id=13812345678", "#13812345678",
        ).forEach { assertFalse(it, phone(it)) }
    }

    @Test fun linksAreNotPhones() {
        listOf(
            "https://www.bilibili.com/video/BV1xx411c7mD?p=13812345678",
            "https://example.com/u/13812345678", "www.example.com/0101234567",
        ).forEach { assertFalse(it, phone(it)) }
    }

    @Test fun recordWithPhoneAndEmailIsInBoth() {
        val card = "张三 13812345678 zhangsan@example.com"
        assertTrue(phone(card))
        assertTrue(email(card))
    }

    @Test fun addressNeedsANumberBeforeHao() {
        assertTrue(address("北京市朝阳区建国路88号"))
        assertTrue(address("上海市静安区南京西路1266号"))
        assertTrue(address("浙江省杭州市西湖区文三路"))
        assertTrue(address("广州市天河区体育西路 12号"))
        assertTrue(address("〒150-0002 東京都渋谷区渋谷2丁目"))
        assertFalse(address("市场部工号 2024012345"))
        assertFalse(address("城市型号 A12"))
        assertFalse(address("工号 2024.12"))
    }

    @Test fun onlyCategoriesCanBeClearedOnTheirOwn() {
        assertEquals(
            listOf(ClipboardFilter.TEXT, ClipboardFilter.LINK, ClipboardFilter.ADDRESS, ClipboardFilter.PHONE,
                ClipboardFilter.EMAIL, ClipboardFilter.IMAGE),
            ClipboardFilter.entries.filter { it.clearable })
    }
}
