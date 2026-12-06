package com.smartresident.card;

import java.util.UUID;

/** Kết quả GET_CARD_INFO. state: 0 BLANK, 1 INITIALIZED, 2 ACTIVE, 3 BLOCKED; flags bit0 = PIN_MUST_CHANGE. */
public record CardInfo(UUID cardId, int verMajor, int verMinor, int state, int flags, int pinTriesLeft, int pukTriesLeft) {

    public boolean isBlank() { return state == Apdu.STATE_BLANK; }

    public boolean pinMustChange() { return (flags & Apdu.FLAG_PIN_MUST_CHANGE) != 0; }

    /** Tên trạng thái: BLANK / INITIALIZED / ACTIVE / BLOCKED. */
    public String stateName() { return Apdu.stateName(state); }

    public String appletVersion() { return verMajor + "." + verMinor; }
}
