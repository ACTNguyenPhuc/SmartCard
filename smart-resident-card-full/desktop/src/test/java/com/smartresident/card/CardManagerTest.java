package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class CardManagerTest {

    static final char[] PIN = "123456".toCharArray();
    static final byte[] PUK = "87654321".getBytes();

    SimulatedCardTransport sim;
    CardManager mgr;
    List<CardState> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        sim = new SimulatedCardTransport((Path) null);
        mgr = new CardManager(sim, false);
        mgr.addListener((s, r) -> events.add(s));
        mgr.refresh();
    }

    @AfterEach
    void tearDown() { mgr.shutdown(); }

    static void awaitTrue(BooleanSupplier c) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
        assertTrue(c.getAsBoolean(), "điều kiện không đạt trong 5s");
    }

    @Test
    void simulatorReaderAlwaysPresentAndSelectedByDefault() {
        assertEquals(List.of(SimulatedCardTransport.READER_NAME), mgr.readers());
        assertEquals(SimulatedCardTransport.READER_NAME, mgr.selectedReader());
        assertSame(sim, mgr.simulator());
        assertEquals(CardState.NO_CARD, mgr.state());
    }

    @Test
    void fullStateMachineWithSimulator() {
        assertEquals(CardState.NO_CARD, mgr.state());
        sim.insertBlankCard();
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
        assertEquals(List.of(CardState.CARD_DETECTED, CardState.APPLET_SELECTED), events, "phải đi qua CARD_DETECTED");

        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
        assertEquals(Apdu.STATE_ACTIVE, mgr.cardInfo().state());

        svc.verifyPin(PIN.clone());
        assertEquals(CardState.PIN_VERIFIED, mgr.state());
        assertTrue(mgr.isPinVerified());

        svc.resetSession();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());

        svc.verifyPin(PIN.clone());
        assertEquals(CardState.PIN_VERIFIED, mgr.state());
        sim.removeCard();
        mgr.refresh();
        assertEquals(CardState.NO_CARD, mgr.state());
        assertFalse(mgr.isPinVerified());
        assertEquals(CardState.NO_CARD, events.get(events.size() - 1));
        assertEquals(CardState.PIN_VERIFIED, events.get(events.size() - 2));
    }

    @Test
    void pinVerifiedDroppedOnReinsertAndPowerReset() {
        sim.insertBlankCard();
        mgr.refresh();
        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        svc.verifyPin(PIN.clone());
        assertEquals(CardState.PIN_VERIFIED, mgr.state());
        sim.reset();           // reset nguồn, thẻ vẫn cắm
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
        svc.verifyPin(PIN.clone());
        sim.removeCard();
        sim.insertCard();       // rút và cắm lại giữa hai lần dò
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
        assertFalse(mgr.isPinVerified());
    }

    @Test
    void pinBlockedBecomesCardBlockedAndUnblockRestores() {
        sim.insertBlankCard();
        mgr.refresh();
        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        for (int i = 0; i < 3; i++) {
            try { svc.verifyPin("000000".toCharArray()); } catch (AppException e) { /* mong đợi */ }
        }
        assertEquals(CardState.CARD_BLOCKED, mgr.state());
        svc.unblockPin(PUK.clone(), "654321".toCharArray());
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
    }

    @Test
    void appletBlockedStateAndServerSideStates() {
        sim.insertBlankCard();
        mgr.refresh();
        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        assertEquals(CardState.CARD_BLOCKED, mgr.state());
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        assertEquals(CardState.APPLET_SELECTED, mgr.state());

        mgr.markRevokedByServer(true);
        assertEquals(CardState.CARD_REVOKED, mgr.state());
        svc.verifyPin(PIN.clone());
        assertEquals(CardState.CARD_REVOKED, mgr.state(), "thu hồi ưu tiên hơn PIN_VERIFIED");
        mgr.markRevokedByServer(false);
        assertEquals(CardState.PIN_VERIFIED, mgr.state());
        mgr.setServerSideState(CardManager.ServerSideState.BLOCKED);
        assertEquals(CardState.CARD_BLOCKED, mgr.state());
        sim.removeCard();
        mgr.refresh();
        sim.insertCard();
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state(), "trạng thái server không dính sang lần cắm sau");
    }

    @Test
    void serviceThrowsWhenNotUsable() {
        AppException e = assertThrows(AppException.class, mgr::service);
        assertEquals(ErrorCode.CARD_NOT_PRESENT, e.code());
        mgr.select(null);
        assertEquals(CardState.NO_READER, mgr.state());
        assertEquals(ErrorCode.READER_NOT_FOUND, assertThrows(AppException.class, mgr::service).code());
        assertEquals(ErrorCode.READER_NOT_FOUND, assertThrows(AppException.class, () -> mgr.select("Reader không tồn tại")).code());
        mgr.select(SimulatedCardTransport.READER_NAME);
        assertEquals(CardState.NO_CARD, mgr.state());
        sim.insertBlankCard();
        assertNotNull(mgr.service()); // service() tự dò lại khi thẻ vừa được cắm
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
    }

    @Test
    void cardLostMidCommand_AT17() {
        sim.insertBlankCard();
        mgr.refresh();
        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        svc.verifyPin(PIN.clone());
        assertEquals(CardState.PIN_VERIFIED, mgr.state());

        sim.removeCardAfterCommands(0);
        AppException e = assertThrows(AppException.class, () -> svc.signTransaction(new byte[] {1, 1, 2, 0, 3}));
        assertEquals(ErrorCode.CARD_NOT_PRESENT, e.code());
        // trạng thái được cập nhật ngay, không cần chờ polling; không crash
        assertEquals(CardState.NO_CARD, mgr.state());
        assertFalse(mgr.isPinVerified());
        mgr.refresh();
        assertEquals(CardState.NO_CARD, mgr.state());
        assertEquals(ErrorCode.CARD_NOT_PRESENT, assertThrows(AppException.class, mgr::service).code());

        sim.insertCard();
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
    }

    @Test
    void unsupportedAppletMapsToAppletNotSupported() {
        // transport thật không có applet: dùng manager với thẻ mô phỏng nhưng AID sai không thể -> dùng transport tùy biến
        CardTransport broken = new CardTransport() {
            public byte[] transmit(byte[] apdu) { return new byte[] {0x6A, (byte) 0x82}; }
            public boolean isCardPresent() { return true; }
            public String readerName() { return "x"; }
            public void close() { }
        };
        CardService svc = new CardService(broken);
        assertEquals(ErrorCode.APPLET_NOT_SUPPORTED, assertThrows(AppException.class, svc::getCardInfo).code());
    }

    @Test
    void pinSessionTimeoutResetsToAppletSelected() throws Exception {
        sim.insertBlankCard();
        mgr.refresh();
        CardService svc = mgr.service();
        com.smartresident.testsupport.CardTestSupport.personalize(svc, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        mgr.setPinSessionTimeoutMs(30);
        svc.verifyPin(PIN.clone());
        assertEquals(CardState.PIN_VERIFIED, mgr.state());
        Thread.sleep(80);
        mgr.refresh();
        assertEquals(CardState.APPLET_SELECTED, mgr.state());
    }

    @Test
    void backgroundPollingDetectsInsertAndRemoveWithoutRefresh() throws Exception {
        mgr.startPolling(30);
        sim.insertBlankCard();
        awaitTrue(() -> mgr.state() == CardState.APPLET_SELECTED);
        sim.removeCard();
        awaitTrue(() -> mgr.state() == CardState.NO_CARD);
        // listener ném lỗi không làm hỏng polling
        mgr.addListener((s, r) -> { throw new IllegalStateException("listener lỗi"); });
        sim.insertCard();
        awaitTrue(() -> mgr.state() == CardState.APPLET_SELECTED);
    }

    @Test
    void listenerRemoval() {
        CardStateListener l = (s, r) -> events.add(CardState.ERROR);
        mgr.addListener(l);
        mgr.removeListener(l);
        sim.insertBlankCard();
        mgr.refresh();
        assertFalse(events.contains(CardState.ERROR));
    }

    @Test
    void singletonExposesSimulatorReader() {
        CardManager g = CardManager.get();
        assertSame(g, CardManager.get());
        assertTrue(g.readers().contains(SimulatedCardTransport.READER_NAME));
        assertNotNull(g.simulator());
    }
}
