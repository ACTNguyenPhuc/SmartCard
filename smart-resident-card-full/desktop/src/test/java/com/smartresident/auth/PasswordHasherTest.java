package com.smartresident.auth;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {

    @Test
    void hashAndVerify() {
        String h = PasswordHasher.hash("Matkhau@123".toCharArray());
        assertTrue(h.startsWith("$2a$10$"), h);
        assertNotEquals("Matkhau@123", h);
        assertTrue(PasswordHasher.verify("Matkhau@123".toCharArray(), h));
        assertFalse(PasswordHasher.verify("matkhau@123".toCharArray(), h));
        assertFalse(PasswordHasher.verify("".toCharArray(), h));
    }

    @Test
    void saltedHashesDiffer() {
        char[] p = "SamePassword1".toCharArray();
        assertNotEquals(PasswordHasher.hash(p), PasswordHasher.hash(p));
    }

    @Test
    void policyMinimumEightCharacters() {
        AppException e = assertThrows(AppException.class, () -> PasswordHasher.hash("Ab1!xyz".toCharArray()));
        assertEquals(ErrorCode.VALIDATION_ERROR, e.code());
        assertDoesNotThrow(() -> PasswordHasher.hash("Ab1!xyz9".toCharArray()));
        assertFalse(PasswordHasher.meetsPolicy(null));
        assertFalse(PasswordHasher.meetsPolicy("        ".toCharArray()));
        assertFalse(PasswordHasher.meetsPolicy("a".repeat(80).toCharArray()));
        assertTrue(PasswordHasher.meetsPolicy("Demo@123".toCharArray()));
    }

    @Test
    void verifyToleratesBadInputsAndOtherBcryptPrefixes() {
        assertFalse(PasswordHasher.verify("x".toCharArray(), null));
        assertFalse(PasswordHasher.verify("x".toCharArray(), "not-a-hash"));
        assertFalse(PasswordHasher.verify(null, "$2a$10$abcdefghijklmnopqrstuuABCDEFGHIJKLMNOPQRSTUVWXYZ01234"));
        String h = PasswordHasher.hash("Matkhau@123".toCharArray());
        assertTrue(PasswordHasher.verify("Matkhau@123".toCharArray(), "$2b$" + h.substring(4)));
        assertTrue(PasswordHasher.verify("Matkhau@123".toCharArray(), "$2y$" + h.substring(4)));
    }

    @Test
    void dummyVerifyAlwaysFalse() {
        assertFalse(PasswordHasher.dummyVerify("anything".toCharArray()));
        assertFalse(PasswordHasher.dummyVerify(null));
    }
}
