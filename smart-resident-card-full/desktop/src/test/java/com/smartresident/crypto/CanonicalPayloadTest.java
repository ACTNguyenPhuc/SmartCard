package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalPayloadTest {

    private static final UUID CARD = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final UUID KEY = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID CHALLENGE = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final UUID TX = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef");

    private static byte[] nonce(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (i + 1);
        return b;
    }

    private static CanonicalPayload full() {
        return new CanonicalPayload()
                .setReference("BOOKING-2024-0001")
                .setMerchantOrServiceId("GYM-01")
                .setCurrency("VND")
                .setAmountMinor(150_000L)
                .setTransactionId(TX)
                .setTimestampMillis(1_700_000_000_123L)
                .setNonce(nonce(16))
                .setChallengeId(CHALLENGE)
                .setKeyId(KEY)
                .setCardId(CARD)
                .setOperation(Operation.PAYMENT);
    }

    @Test
    void tagsAreAscendingRegardlessOfSetterOrder() {
        byte[] p = full().build();
        assertEquals(0x01, p[0]);
        int i = 1, last = 0, count = 0;
        while (i < p.length) {
            int tag = p[i] & 0xFF;
            int len = p[i + 1] & 0xFF;
            assertTrue(tag > last, "tag phải tăng dần");
            last = tag;
            i += 2 + len;
            count++;
        }
        assertEquals(p.length, i);
        assertEquals(11, count);
    }

    @Test
    void exactEncodingMatchesSpec() {
        byte[] p = new CanonicalPayload().setOperation(Operation.CARD_AUTH).setCardId(CARD)
                .setTimestampMillis(0x0102030405060708L).setAmountMinor(-2L).setCurrency("VND").build();
        String expected = "01"
                + "010200" + "01"
                + "0210" + "00112233445566778899aabbccddeeff"
                + "0608" + "0102030405060708"
                + "0808" + "fffffffffffffffe"
                + "0903" + "564e44";
        assertEquals(expected, HexFormat.of().formatHex(p));
    }

    @Test
    void roundTripAllFields() {
        CanonicalPayload src = full();
        byte[] bytes = src.build();
        CanonicalPayload p = CanonicalPayload.parse(bytes);
        assertEquals(Operation.PAYMENT, p.getOperation());
        assertEquals(CARD, p.getCardId());
        assertEquals(KEY, p.getKeyId());
        assertEquals(CHALLENGE, p.getChallengeId());
        assertArrayEquals(nonce(16), p.getNonce());
        assertEquals(1_700_000_000_123L, p.getTimestampMillis());
        assertEquals(TX, p.getTransactionId());
        assertEquals(150_000L, p.getAmountMinor());
        assertEquals("VND", p.getCurrency());
        assertEquals("GYM-01", p.getMerchantString());
        assertNull(p.getMerchantUuid());
        assertEquals("BOOKING-2024-0001", p.getReference());
        assertArrayEquals(bytes, p.build());
        assertEquals(src, p);
        assertEquals(src.hashCode(), p.hashCode());
    }

    @Test
    void merchantUuidRoundTripAndNegativeAmountAndUnicodeReference() {
        UUID m = UUID.randomUUID();
        byte[] b = new CanonicalPayload().setOperation(Operation.PARCEL_HANDOVER)
                .setMerchantOrServiceId(m).setAmountMinor(Long.MIN_VALUE).setCurrency("VND")
                .setReference("Bưu phẩm số 7 — Đã nhận").build();
        CanonicalPayload p = CanonicalPayload.parse(b);
        assertEquals(m, p.getMerchantUuid());
        assertNull(p.getMerchantString());
        assertEquals(Long.MIN_VALUE, p.getAmountMinor());
        assertEquals("Bưu phẩm số 7 — Đã nhận", p.getReference());
    }

    @Test
    void operationCodes() {
        assertEquals(1, Operation.CARD_AUTH.code());
        assertEquals(2, Operation.CARD_PRESENCE.code());
        assertEquals(3, Operation.PAYMENT.code());
        assertEquals(4, Operation.PARCEL_HANDOVER.code());
        assertEquals(5, Operation.FACILITY_CHECKIN.code());
        assertEquals(6, Operation.FACILITY_CHECKOUT.code());
        assertEquals(7, Operation.TOPUP.code());
        assertArrayEquals(new byte[] {0, 5}, Operation.FACILITY_CHECKIN.bytes());
        assertEquals(Operation.FACILITY_CHECKOUT, Operation.fromBytes(new byte[] {0, 6}));
        assertThrows(AppException.class, () -> Operation.fromCode(8));
    }

    @Test
    void maximumPayloadWithinLimit() {
        byte[] p = new CanonicalPayload().setOperation(Operation.PAYMENT).setCardId(CARD).setKeyId(KEY)
                .setChallengeId(CHALLENGE).setNonce(nonce(32)).setTimestampMillis(1).setTransactionId(TX)
                .setAmountMinor(1).setCurrency("VND").setMerchantOrServiceId("x".repeat(32))
                .setReference("y".repeat(48)).build();
        assertTrue(p.length <= 240);
        assertEquals(220, p.length);
    }

    private static void assertValidation(Runnable r) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(ErrorCode.VALIDATION_ERROR, e.code());
    }

    @Test
    void validationLimits() {
        assertValidation(() -> new CanonicalPayload().build()); // thiếu operation
        CanonicalPayload base = new CanonicalPayload().setOperation(Operation.CARD_AUTH);
        assertValidation(() -> base.setNonce(nonce(15)).build());
        assertValidation(() -> base.setNonce(nonce(33)).build());
        base.setNonce(nonce(32)).build();
        base.setNonce(nonce(16)).build();
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(1).setCurrency("VN").build());
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(1).setCurrency("VNDD").build());
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(1).setCurrency("VÑD").build());
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(1).build());   // thiếu currency
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setCurrency("VND").build());  // thiếu amount
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setReference("z".repeat(49)).build());
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setReference("ư".repeat(25)).build()); // 50 byte UTF-8
        assertValidation(() -> new CanonicalPayload().setOperation(Operation.PAYMENT).setMerchantOrServiceId("m".repeat(33)).build());
        assertValidation(() -> new CanonicalPayload().setMerchantOrServiceId("m".repeat(16))); // nhập nhằng với UUID
        new CanonicalPayload().setOperation(Operation.PAYMENT).setReference("ư".repeat(24)).build(); // 48 byte OK
    }

    @Test
    void parseRejectsMalformed() {
        byte[] good = full().build();
        // sai version
        byte[] v = good.clone(); v[0] = 0x02;
        assertValidation(() -> CanonicalPayload.parse(v));
        // cắt cụt
        assertValidation(() -> CanonicalPayload.parse(Arrays.copyOf(good, good.length - 1)));
        assertValidation(() -> CanonicalPayload.parse(new byte[0]));
        assertValidation(() -> CanonicalPayload.parse(null));
        // byte dư (một byte tag lẻ)
        byte[] extra = Arrays.copyOf(good, good.length + 1);
        assertValidation(() -> CanonicalPayload.parse(extra));
        // tag không tăng dần (card_id rồi operation)
        byte[] unordered = HexFormat.of().parseHex("01" + "0210" + "00112233445566778899aabbccddeeff" + "010200" + "01");
        assertValidation(() -> CanonicalPayload.parse(unordered));
        // trùng tag
        byte[] dup = HexFormat.of().parseHex("01" + "010200" + "01" + "010200" + "01");
        assertValidation(() -> CanonicalPayload.parse(dup));
        // tag lạ
        byte[] unknown = HexFormat.of().parseHex("01" + "010200" + "01" + "0F0100");
        assertValidation(() -> CanonicalPayload.parse(unknown));
        // độ dài sai cho card_id
        byte[] badLen = HexFormat.of().parseHex("01" + "010200" + "01" + "0204" + "00112233");
        assertValidation(() -> CanonicalPayload.parse(badLen));
        // nonce quá ngắn
        byte[] shortNonce = HexFormat.of().parseHex("01" + "010200" + "01" + "0504" + "00112233");
        assertValidation(() -> CanonicalPayload.parse(shortNonce));
        // thao tác không biết
        byte[] badOp = HexFormat.of().parseHex("01" + "010200" + "09");
        assertValidation(() -> CanonicalPayload.parse(badOp));
    }

    @Test
    void equalsContext() {
        byte[] n = nonce(16);
        CanonicalPayload p = new CanonicalPayload().setOperation(Operation.CARD_AUTH).setCardId(CARD).setKeyId(KEY)
                .setChallengeId(CHALLENGE).setNonce(n);
        assertTrue(p.equalsContext(Operation.CARD_AUTH, CARD, KEY, CHALLENGE, n.clone()));
        assertFalse(p.equalsContext(Operation.PAYMENT, CARD, KEY, CHALLENGE, n));
        assertFalse(p.equalsContext(Operation.CARD_AUTH, UUID.randomUUID(), KEY, CHALLENGE, n));
        assertFalse(p.equalsContext(Operation.CARD_AUTH, CARD, UUID.randomUUID(), CHALLENGE, n));
        assertFalse(p.equalsContext(Operation.CARD_AUTH, CARD, KEY, UUID.randomUUID(), n));
        byte[] n2 = n.clone(); n2[0] ^= 1;
        assertFalse(p.equalsContext(Operation.CARD_AUTH, CARD, KEY, CHALLENGE, n2));
        assertFalse(p.equalsContext(Operation.CARD_AUTH, CARD, KEY, CHALLENGE, null));
        CanonicalPayload other = CanonicalPayload.parse(p.build());
        assertTrue(p.equalsContext(other));
        assertFalse(p.equalsContext((CanonicalPayload) null));
    }

    @Test
    void toStringDoesNotLeakNonce() {
        byte[] n = new byte[16];
        Arrays.fill(n, (byte) 0x7A);
        String s = new CanonicalPayload().setOperation(Operation.CARD_AUTH).setNonce(n).toString();
        assertFalse(s.contains("7A") || s.contains("7a") || s.contains(new String(n, StandardCharsets.US_ASCII)));
    }
}
