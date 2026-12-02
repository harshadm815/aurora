package app.aurora.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class MathsTest {
    private val utc = TimeZone.getTimeZone("UTC")

    /** 2026-12-[day] at [hour]:[minute], UTC. 1 December 2026 is a Tuesday. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(utc).apply {
        clear(); set(2026, Calendar.DECEMBER, day, hour, minute)
    }.timeInMillis

    private val morning = at(1, 10, 5)

    private fun calc(expression: String): Double? = Maths.calculate(expression)

    private fun dates(text: String): String? = Maths.answer(Ask.Dates(text), morning, utc)

    @Test
    fun sums() {
        assertEquals(87.0, calc("12*7+3")!!, 1e-9)
        assertEquals(3.0, calc("(4+5)/3")!!, 1e-9)
        assertEquals(36.0, calc("15% of 240")!!, 1e-9)
        assertEquals(36.0, calc("15 percent of 240")!!, 1e-9)
        assertEquals(9.0, calc("square root of 81")!!, 1e-9)
        assertEquals(9.0, calc("the square root of 81")!!, 1e-9)
        assertEquals(3.0, calc("cube root of 27")!!, 1e-9)
        assertEquals(1024.0, calc("2^10")!!, 1e-9)
        assertEquals(1024.0, calc("2 to the power of 10")!!, 1e-9)
        assertEquals(25.0, calc("5 squared")!!, 1e-9)
        assertEquals(27.0, calc("3 cubed")!!, 1e-9)
        assertEquals(84.0, calc("12 x 7")!!, 1e-9)
        assertEquals(84.0, calc("12×7")!!, 1e-9)
        assertEquals(7.0, calc("84 ÷ 12")!!, 1e-9)
        assertEquals(8.0, calc("5 plus 3")!!, 1e-9)
        assertEquals(2.5, calc("10 divided by 4")!!, 1e-9)
        assertEquals(-4.0, calc("-2^2")!!, 1e-9)
        assertEquals(14.0, calc("2(3+4)")!!, 1e-9)
        assertEquals(1001.0, calc("1,000 + 1")!!, 1e-9)
        assertEquals(2 * Math.PI, calc("pi * 2")!!, 1e-9)
        assertEquals(0.5, calc("2^-1")!!, 1e-9)
    }

    @Test
    fun not_sums() {
        assertNull(calc("1/0"))
        assertNull(calc("hello"))
        assertNull(calc("5 +"))
        assertNull(calc("(1+2"))
        assertNull(calc(""))
        assertNull(calc("sqrt -4"))
        assertNull(calc("5 apples"))
        assertNull(calc("1.2.3 + 1"))
        assertNull(calc("98765 43210"))
    }

    @Test
    fun adding_or_taking_off_a_percent_works_like_a_calculator() {
        assertEquals(1180.0, calc("1000 + 18%")!!, 1e-9)                 // GST
        assertEquals(450.0, calc("500 - 10%")!!, 1e-9)                   // a discount
        assertEquals(1180.0, calc("1000 plus 18 percent")!!, 1e-9)
        assertEquals(1239.0, calc("1000 + 18% + 5%")!!, 1e-9)            // one after the other
        assertEquals(1150.0, calc("1000 + (10+5)%")!!, 1e-9)
        assertEquals(1009.0, calc("1000 + 18% of 50")!!, 1e-9)           // a percent of something is a number
        assertEquals(36.0, calc("15% of 240")!!, 1e-9)
        assertEquals(0.18, calc("18%")!!, 1e-9)
        assertEquals(180.0, calc("1000 * 18%")!!, 1e-9)
        assertEquals(1180.0, calc("(1000 + 18%)")!!, 1e-9)
        assertEquals(1000.18, calc("1000 + 0.18")!!, 1e-9)
        assertEquals(1000.18, calc("1000 + 9% * 2")!!, 1e-9)             // multiplied: a plain number again
        assertNull(calc("18% + 1000"))                                   // which percent of what? not sure
        assertNull(calc("10% - 5%"))
        assertEquals("1000 + 18% = 1180", Maths.answer(Ask.Calculate("1000 + 18%"), morning, utc))
    }

    @Test
    fun conversions() {
        assertEquals(3.106856, Maths.convert(5.0, "km", "miles")!!, 1e-6)
        assertEquals(37.777778, Maths.convert(100.0, "f", "c")!!, 1e-6)
        assertEquals(32.0, Maths.convert(0.0, "°C", "fahrenheit")!!, 1e-9)
        assertEquals(273.15, Maths.convert(0.0, "degrees celsius", "kelvin")!!, 1e-9)
        assertEquals(5.511557, Maths.convert(2.5, "kg", "pounds")!!, 1e-6)
        assertEquals(1000.0, Maths.convert(1.0, "gb", "mb")!!, 1e-9)
        assertEquals(1.5, Maths.convert(90.0, "minutes", "hours")!!, 1e-9)
        assertEquals(62.137119, Maths.convert(100.0, "km/h", "mph")!!, 1e-6)
        assertEquals(43560.0, Maths.convert(1.0, "acre", "square feet")!!, 1e-6)
        assertEquals(1000.0, Maths.convert(1.0, "litre", "ml")!!, 1e-9)
        assertEquals(2.54, Maths.convert(1.0, "inch", "cm")!!, 1e-9)
        assertEquals(1.8288, Maths.convert(6.0, "feet", "metres")!!, 1e-9)
        assertNull(Maths.convert(5.0, "km", "kg"))                 // different kinds
        assertNull(Maths.convert(5.0, "furlongs", "km"))           // not known
        assertNull(Maths.convert(5.0, "dollars", "rupees"))
    }

    @Test
    fun numbers_are_short() {
        assertEquals("12", Maths.number(12.0))
        assertEquals("3.5", Maths.number(3.5))
        assertEquals("0.333333", Maths.number(1.0 / 3))
        assertEquals("0.666667", Maths.number(2.0 / 3))
        assertEquals("1200", Maths.number(1200.0))
        assertEquals("1000000", Maths.number(1e6))
        assertEquals("0.3", Maths.number(0.1 + 0.2))
        assertEquals("0", Maths.number(-0.0))
        assertEquals("-4", Maths.number(-4.0))
        assertEquals("0", Maths.number(1e-9))
    }

    @Test
    fun answers() {
        assertEquals("15% of 240 = 36", Maths.answer(Ask.Calculate("15% of 240"), morning, utc))
        assertEquals("5 km = 3.106856 miles", Maths.answer(Ask.Convert(5.0, "km", "miles"), morning, utc))
        assertEquals("100 °F = 37.777778 °C", Maths.answer(Ask.Convert(100.0, "f", "c"), morning, utc))
        assertEquals("1 mile = 1.609344 km", Maths.answer(Ask.Convert(1.0, "mile", "km"), morning, utc))
        assertEquals("It's 10:05.", Maths.answer(Ask.TimeNow, morning, utc))
        assertEquals("Today is Tuesday, 1 December 2026.", Maths.answer(Ask.DateToday, morning, utc))
        assertNull(Maths.answer(Ask.Battery, morning, utc))
        assertNull(Maths.answer(Ask.Calculate("hello"), morning, utc))
    }

    @Test
    fun date_questions() {
        assertEquals("24 days until Friday, 25 December 2026.", dates("how many days until 25 December"))
        assertEquals("24 days until Friday, 25 December 2026.", dates("How many days until Christmas?"))
        assertEquals("24 days until Friday, 25 December 2026.", dates("how many days until 25/12/2026"))
        assertEquals("3 weeks and 3 days (24 days) until Friday, 25 December 2026.", dates("how many weeks until christmas"))
        assertEquals("3 months (90 days) until Monday, 1 March 2027.", dates("how many months until 1 March 2027"))
        assertEquals("That's today: Tuesday, 1 December 2026.", dates("how many days until 1 December"))
        assertEquals("That was 334 days ago (Thursday, 1 January 2026).", dates("how many days until 1 Jan 2026"))
        assertEquals("It's been 334 days since Thursday, 1 January 2026.", dates("how many days since 1 January"))
        assertEquals("15 January 2027 is a Friday.", dates("what day is 15 Jan 2027"))
        assertEquals("15 August 1947 was a Friday.", dates("what day was 15 August 1947"))
        assertEquals("4 December 2026 is a Friday.", dates("what day is next friday"))
        assertEquals("In 10 days it will be Friday, 11 December 2026.", dates("what's the date in 10 days"))
        assertEquals("In 2 weeks it will be Tuesday, 15 December 2026.", dates("what date will it be in two weeks"))
        assertEquals("10 days ago it was Saturday, 21 November 2026.", dates("what was the date 10 days ago"))
        assertNull(dates("how many days until 31 February"))
        assertNull(dates("how many days until my birthday"))
        assertNull(dates("what day is it like outside"))
    }
}
