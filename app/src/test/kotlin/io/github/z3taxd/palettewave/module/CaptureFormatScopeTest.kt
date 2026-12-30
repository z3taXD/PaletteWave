package io.github.z3taxd.palettewave.module

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureFormatScopeTest {
    @Test
    fun allowsOnlyExactFormatInstanceWithinThreadLocalScope() {
        val scope = CaptureFormatScope()
        val a = Any()
        val b = Any()
        assertFalse(scope.allows(a))
        val inside = scope.withFormat(a) {
            assertTrue(scope.allows(a))
            assertFalse(scope.allows(b))
            scope.withFormat(b) {
                assertTrue(scope.allows(b))
                assertFalse(scope.allows(a))
            }
            assertTrue(scope.allows(a))
            true
        }
        assertTrue(inside)
        assertFalse(scope.allows(a))
    }
}
