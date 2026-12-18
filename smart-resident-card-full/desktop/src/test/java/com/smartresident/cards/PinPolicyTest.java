package com.smartresident.cards;

import com.smartresident.cards.service.PinPolicy;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.junit.jupiter.api.Assertions.*;

/** Chính sách PIN (6–8 chữ số, không dễ đoán, PIN mặc định cấu hình) và PUK (8–16 chữ số). */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class PinPolicyTest {

    private static void rejected(Runnable r) {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, r::run).code());
    }

    @Test
    void chosenPinRules() {
        assertDoesNotThrow(() -> PinPolicy.validate("739204".toCharArray()));
        assertDoesNotThrow(() -> PinPolicy.validate("73920418".toCharArray()));
        rejected(() -> PinPolicy.validate("12345".toCharArray()));        // quá ngắn
        rejected(() -> PinPolicy.validate("739204185".toCharArray()));    // quá dài
        rejected(() -> PinPolicy.validate("73a204".toCharArray()));       // không phải chữ số
        rejected(() -> PinPolicy.validate("111111".toCharArray()));       // lặp
        rejected(() -> PinPolicy.validate("654321".toCharArray()));       // dãy giảm
        rejected(() -> PinPolicy.validate("123456".toCharArray()));       // dãy tăng
        rejected(() -> PinPolicy.validate(null));
    }

    @Test
    void defaultPinIsConfigurableConstantAndCannotBeChosen() {
        assertArrayEquals("123456".toCharArray(), PinPolicy.defaultPin());
        assertTrue(PinPolicy.isDefaultPin("123456".toCharArray()));
        assertFalse(PinPolicy.isDefaultPin("739204".toCharArray()));
        rejected(() -> PinPolicy.validateNewPin("123456".toCharArray()));
        assertDoesNotThrow(() -> PinPolicy.validateNewPin("739204".toCharArray()));
        // đổi cấu hình: PIN mặc định mới (được miễn luật dễ đoán), PIN mặc định cũ chọn lại thì vẫn bị chặn bởi luật dễ đoán
        CardFixtures.exec("UPDATE app_setting SET setting_value='246810' WHERE setting_key='card.default_pin'");
        com.smartresident.admin.ConfigService.clearCache();
        assertArrayEquals("246810".toCharArray(), PinPolicy.defaultPin());
        rejected(() -> PinPolicy.validateNewPin("246810".toCharArray()));
        com.smartresident.admin.ConfigService.clearCache();
    }

    @Test
    void pukRulesAndRandomIssuePuk() {
        assertDoesNotThrow(() -> PinPolicy.validatePuk("58203947".toCharArray()));           // 8
        assertDoesNotThrow(() -> PinPolicy.validatePuk("5820394716283950".toCharArray()));   // 16
        rejected(() -> PinPolicy.validatePuk("5820394".toCharArray()));                       // 7
        rejected(() -> PinPolicy.validatePuk("58203947162839501".toCharArray()));             // 17
        rejected(() -> PinPolicy.validatePuk("12345678".toCharArray()));
        rejected(() -> PinPolicy.validatePuk("5820394a".toCharArray()));
        char[] p = PinPolicy.randomPuk();
        assertEquals(12, p.length);
        assertDoesNotThrow(() -> PinPolicy.validatePuk(p));
        assertEquals(12, PinPolicy.pukBytes(p).length);
        assertNotEquals(new String(p), new String(PinPolicy.randomPuk()));
    }
}
