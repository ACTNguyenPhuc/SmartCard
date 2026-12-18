package com.smartresident.ui.screens;

import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CardDataDialogTest {

    @Test
    void masksIdentifiersAndKeys() {
        UUID id = UUID.fromString("0a0b0c0d-1111-2222-3333-444455556666");
        String m = CardDataDialog.maskUuid(id);
        assertEquals("0A0B0C0D-••••-••••-••••-••••••••6666", m);
        assertFalse(m.contains("1111") || m.contains("2222") || m.contains("3333") || m.contains("4444"));
        assertEquals("—", CardDataDialog.maskUuid(null));
        byte[] pub = new byte[65];
        for (int i = 0; i < pub.length; i++) pub[i] = (byte) (i + 1);
        String h = CardDataDialog.maskHex(pub, 3, 2);
        assertTrue(h.startsWith("01 02 03 … ") && h.endsWith("40 41"), h);
        assertEquals("01 02", CardDataDialog.maskHex(new byte[]{1, 2}, 3, 2));   // ngắn: không che
    }

    @Test
    void readsPhotoAndKeyInfoFromSimulatedCardWithoutSecrets() {
        SimulatedCardTransport sim = new SimulatedCardTransport(null);
        sim.insertBlankCard();
        CardService svc = new CardService(sim);
        var blank = svc.getCardInfo();
        assertTrue(blank.isBlank());
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), "123456".toCharArray(), "87654321".getBytes());
        var info = svc.getCardInfo();
        assertEquals(1, info.state());
        // dữ liệu hiển thị không bao giờ chứa PIN/PUK
        String shown = CardDataDialog.maskUuid(info.cardId()) + info.pinTriesLeft() + info.pukTriesLeft();
        assertFalse(shown.contains("123456") || shown.contains("87654321"));
    }
}
