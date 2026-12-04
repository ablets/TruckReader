package com.ablets.uaeplatereader.plate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UaePlateParserTest {

    @Test
    fun parsesDubaiLetterPlate() {
        val result = UaePlateParser.parse("DUBAI\nA 12345")
        assertNotNull(result)
        assertEquals("Dubai", result!!.emirate)
        assertEquals("A", result.code)
        assertEquals("12345", result.number)
        assertEquals("Dubai A 12345", result.formatted)
    }

    @Test
    fun parsesAbuDhabiNumericPlate() {
        val result = UaePlateParser.parse("U.A.E ABU DHABI\n11 98765")
        assertNotNull(result)
        assertEquals("Abu Dhabi", result!!.emirate)
        assertEquals("11", result.code)
        assertEquals("98765", result.number)
    }

    @Test
    fun parsesOcrConfusedDigits() {
        val result = UaePlateParser.parse("SHARJAH\nB 1O2S8")
        assertNotNull(result)
        assertEquals("Sharjah", result!!.emirate)
        assertEquals("B", result.code)
        assertEquals("10258", result.number)
    }

    @Test
    fun parsesArabicIndicDigits() {
        val result = UaePlateParser.parse("DUBAI K ١٢٣٤")
        assertNotNull(result)
        assertEquals("Dubai", result!!.emirate)
        assertEquals("K", result.code)
        assertEquals("1234", result.number)
    }

    @Test
    fun parsesReorderedDubaiCodeAndNumber() {
        val result = UaePlateParser.parse("DUBAI\n123\nA")
        assertNotNull(result)
        assertEquals("Dubai", result!!.emirate)
        assertEquals("A", result.code)
        assertEquals("123", result.number)
        assertEquals("Dubai A 123", result.formatted)
    }

    @Test
    fun ignoresNonPlateNoise() {
        val result = UaePlateParser.parse("HELLO WORLD")
        assertNull(result)
    }

    @Test
    fun stabilizerRequiresConsensus() {
        val stabilizer = PlateStabilizer(windowSize = 5, minConsensus = 3)
        val p1 = UaePlateParser.parse("DUBAI A 12345")!!
        val p2 = UaePlateParser.parse("DUBAI A 12346")!!

        assertNull(stabilizer.add(p1))
        assertNull(stabilizer.add(p2))
        assertNull(stabilizer.add(p1))
        val stabilized = stabilizer.add(p1)
        assertNotNull(stabilized)
        assertEquals("Dubai A 12345", stabilized!!.formatted)
    }
}
