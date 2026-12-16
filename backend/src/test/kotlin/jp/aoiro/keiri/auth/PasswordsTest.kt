package jp.aoiro.keiri.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class PasswordsTest {
    @Test
    fun hashAndVerify() {
        val h = Passwords.hash("correct horse battery")
        assertTrue(Passwords.verify("correct horse battery", h))
        assertFalse(Passwords.verify("wrong", h))
        assertNotEquals(h, Passwords.hash("correct horse battery")) // salt が毎回違う
        assertFalse(Passwords.verify("x", "broken"))
        assertFailsWith<IllegalArgumentException> { Passwords.requireStrong("short") }
    }

    @Test
    fun throttleCountsAttemptsAndResetsOnSuccess() {
        var now = 0L
        val t = LoginThrottle(maxAttempts = 3, windowMillis = 1000, clock = { now })
        repeat(3) { assertTrue(t.tryAcquire("k")) }
        assertFalse(t.tryAcquire("k"))
        assertTrue(t.tryAcquire("other"))
        now = 1001
        assertTrue(t.tryAcquire("k"))
        t.succeed("k")
        repeat(3) { assertTrue(t.tryAcquire("k")) }
        assertEquals(false, t.tryAcquire("k"))
    }
}
