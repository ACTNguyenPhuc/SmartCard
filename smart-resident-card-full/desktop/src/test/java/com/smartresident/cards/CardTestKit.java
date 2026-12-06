package com.smartresident.cards;

import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Thẻ ảo thuần bộ nhớ (không ghi ~/.smartresident) + chạy trọn wizard cho test. */
final class CardTestKit {
    final SimulatedCardTransport sim = new SimulatedCardTransport(null);
    final CardService svc = new CardService(sim);
    final List<CardManager.ServerSideState> serverStates = new ArrayList<>();
    final CardIssueService issue = new CardIssueService(() -> svc, serverStates::add);

    char[] pin = "482916".toCharArray();
    char[] puk;
    char[] pinInitial;

    CardTestKit() { sim.insertBlankCard(); }

    /** Chạy bước 2..9 và trả phiên đang ở bước 10. */
    IssueSession runUntilActivate(UUID residentId) {
        IssueSession s = issue.begin(residentId);
        s.connectCard();
        s.confirmApplet();
        s.createRecord();
        InitialSecrets sec = s.prepareInitialSecrets();
        pinInitial = sec.pin().clone();
        puk = sec.puk().clone();
        sec.wipe();
        s.generateKey();
        s.registerPublicKey();
        s.changeInitialPin(pin.clone());
        s.verifyKeyOwnership();
        return s;
    }

    IssueResult issueFull(UUID residentId) { return runUntilActivate(residentId).activate(); }

    byte[] pukBytes() {
        byte[] b = new byte[puk.length];
        for (int i = 0; i < b.length; i++) b[i] = (byte) puk[i];
        return b;
    }
}
