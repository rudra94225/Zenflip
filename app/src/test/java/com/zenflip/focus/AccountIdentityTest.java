package com.zenflip.focus;

import org.junit.Test;

import static org.junit.Assert.*;

public class AccountIdentityTest {

    @Test
    public void emailNormalizationAndValidationWorks() {
        assertEquals("ayush@example.com", AccountIdentity.normalizeEmail("  Ayush@Example.COM "));
        assertTrue(AccountIdentity.isValidEmail("rudradev94225@gmail.com"));
        assertFalse(AccountIdentity.isValidEmail(""));
        assertFalse(AccountIdentity.isValidEmail("not-an-email"));
        assertFalse(AccountIdentity.isValidEmail("bad..dots@gmail.com"));
    }

    @Test
    public void usernameValidationRejectsEmailsBotsAndBadChars() {
        assertNull(AccountIdentity.validateUsernameLocally("Rudra_94225"));
        assertNull(AccountIdentity.validateUsernameLocally("Scholar.12"));

        assertNotNull(AccountIdentity.validateUsernameLocally("ab"));
        assertNotNull(AccountIdentity.validateUsernameLocally("user@gmail.com"));
        assertNotNull(AccountIdentity.validateUsernameLocally("Aarav_M"));
        assertNotNull(AccountIdentity.validateUsernameLocally("aarav.m"));
        assertNotNull(AccountIdentity.validateUsernameLocally("bad$name#"));
    }

    @Test
    public void canonicalKeyPreventsLookalikeSpoofing() {
        assertEquals("aaravm", AccountIdentity.normalizeUsernameKey("Aarav_M"));
        assertEquals("aaravm", AccountIdentity.normalizeUsernameKey("aarav.m"));
        assertEquals("aaravm", AccountIdentity.normalizeUsernameKey("AARAV M"));
    }

    @Test
    public void saltedLocalDerivationsAreDeterministicAndValidFormat() {
        String key1 = AccountIdentity.deriveAccountKey("Test@Example.com");
        String key2 = AccountIdentity.deriveAccountKey("test@example.com ");
        assertEquals(key1, key2);
        assertEquals(24, key1.length());
        assertTrue(key1.matches("^[a-f0-9]{24}$"));

        String pid = AccountIdentity.deriveDefaultProfileId("test@example.com");
        assertTrue(pid.startsWith("ZF-"));
        assertEquals(9, pid.length());
    }

    @Test
    public void emailMaskingHidesLocalPart() {
        assertEquals("ru***@gmail.com", AccountIdentity.maskEmailForPrivateDisplay("rudradev94225@gmail.com"));
    }
}
