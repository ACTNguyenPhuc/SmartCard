package com.smartresident.wallet;

import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cardauth.Challenge;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

/** Tiện ích test dùng chung cho facility + wallet: xác thực thẻ bằng khóa JCA (thay chip). */
public final class D2aTestKit {
    private D2aTestKit() {}

    /** Giống CardAuthFlow.authenticate nhưng ký bằng khóa JCA của thẻ test. Cần phiên đã đăng nhập có CARD_VERIFY. */
    public static CardAuthResult authenticate(TestCard tc, Operation op) {
        CardAuthService s = new CardAuthService();
        Challenge ch = s.issueChallenge(tc.cardId(), op, tc.keyId());
        byte[] payload = new CanonicalPayload().operation(op).cardId(tc.cardId()).keyId(tc.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
        return s.verifyChallenge(ch.challengeId(), payload, CardFixtures.sign(tc.keyPair(), payload));
    }

    public static UUID insertBooking(UUID residentId, UUID facilityId, LocalDateTime start, LocalDateTime end, String status) {
        return UUID.fromString(CardFixtures.scalarString(
                "INSERT INTO facility_booking(resident_id, facility_id, start_at, end_at, people_count, status) "
                        + "VALUES (?,?,?,?,1,?) RETURNING booking_id::text",
                residentId, facilityId, Timestamp.valueOf(start), Timestamp.valueOf(end), status));
    }

    public static void setting(String key, String value) {
        CardFixtures.exec("UPDATE app_setting SET setting_value = ? WHERE setting_key = ?", value, key);
        com.smartresident.admin.ConfigService.clearCache();
    }
}
