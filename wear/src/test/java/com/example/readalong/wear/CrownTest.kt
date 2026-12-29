package com.example.readalong.wear

import org.junit.Assert.assertEquals
import org.junit.Test

class CrownTest {
    @Test fun smallTurnsWorkAndReversingRespondsImmediately() {
        val crown = Crown()
        assertEquals(1, crown.step(-.05f, 10))
        assertEquals(0, crown.step(-.05f, 30))
        assertEquals(-1, crown.step(.05f, 40))
        assertEquals(-1, crown.step(.05f, 140))
    }

    @Test fun idleEventsDoNotChangeVolume() {
        val crown = Crown()
        assertEquals(0, crown.step(0f, 0))
        assertEquals(0, crown.step(Float.NaN, 1))
    }
}
