package org.bindx.chat.ui
 
import org.bindx.chat.ui.components.GreetingHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
 
class GreetingHelperTest {
 
    @Test
    fun formatDisplayNameStripsPossessiveApostrophes() {
        assertEquals("Lev", GreetingHelper.formatDisplayName("Lev's"))
        assertEquals("Lev", GreetingHelper.formatDisplayName("Lev's S25 Ultra"))
        assertEquals("Lev", GreetingHelper.formatDisplayName("Lev’s Phone"))
        assertEquals("Lev", GreetingHelper.formatDisplayName("Lev's_Phone"))
        assertEquals("James", GreetingHelper.formatDisplayName("James'"))
        assertEquals("James", GreetingHelper.formatDisplayName("James's Galaxy"))
    }
 
    @Test
    fun formatDisplayNameHandlesPlainAndMultiWordNames() {
        assertEquals("Lev", GreetingHelper.formatDisplayName("Lev"))
        assertEquals("Lev", GreetingHelper.formatDisplayName("lev"))
        assertEquals("John", GreetingHelper.formatDisplayName("John Doe's Pixel"))
        assertEquals("Alice", GreetingHelper.formatDisplayName("alice-device"))
    }
 
    @Test
    fun formatDisplayNameReturnsNullForGenericOrEmpty() {
        assertNull(GreetingHelper.formatDisplayName("Galaxy S25"))
        assertNull(GreetingHelper.formatDisplayName("Phone"))
        assertNull(GreetingHelper.formatDisplayName("Tablet"))
        assertNull(GreetingHelper.formatDisplayName(""))
        assertNull(GreetingHelper.formatDisplayName("   "))
        assertNull(GreetingHelper.formatDisplayName("'s"))
    }
 
    @Test
    fun getTimeGreetingReturnsCorrectSalutation() {
        assertEquals("Good morning", GreetingHelper.getTimeGreeting(5))
        assertEquals("Good morning", GreetingHelper.getTimeGreeting(9))
        assertEquals("Good morning", GreetingHelper.getTimeGreeting(11))
 
        assertEquals("Good afternoon", GreetingHelper.getTimeGreeting(12))
        assertEquals("Good afternoon", GreetingHelper.getTimeGreeting(14))
        assertEquals("Good afternoon", GreetingHelper.getTimeGreeting(16))
 
        assertEquals("Good evening", GreetingHelper.getTimeGreeting(17))
        assertEquals("Good evening", GreetingHelper.getTimeGreeting(22))
        assertEquals("Good evening", GreetingHelper.getTimeGreeting(2))
    }
}
