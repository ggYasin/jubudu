package app.jubudu.ui.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLooksTest {
    @Test
    fun `name icon and colour round trip`() {
        val stored = AccountLooks.encode("Salary", AccountLook("piggy", 3))
        assertEquals("Salary", AccountLooks.name(stored))
        assertEquals(AccountLook("piggy", 3), AccountLooks.look(stored))
    }

    @Test
    fun `a look without a name round trips`() {
        val stored = AccountLooks.encode("  ", AccountLook(null, 7))
        assertNull(AccountLooks.name(stored))
        assertEquals(AccountLook(null, 7), AccountLooks.look(stored.orEmpty().trim()))
    }

    @Test
    fun `a plain nickname is the default look and an empty default clears`() {
        assertEquals("Salary", AccountLooks.name("Salary"))
        assertTrue(AccountLooks.look("Salary").isDefault)
        assertEquals("Salary", AccountLooks.encode("Salary", AccountLook()))
        assertNull(AccountLooks.encode("", AccountLook()))
    }

    @Test
    fun `bad stored values fall back to the default`() {
        assertTrue(AccountLooks.look("x⁣i=nope;c=99").isDefault)
    }
}
