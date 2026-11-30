package com.smartresident.card;

import javax.smartcardio.Card;
import javax.smartcardio.CardChannel;
import javax.smartcardio.CardException;
import javax.smartcardio.CardTerminal;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.ResponseAPDU;
import javax.smartcardio.TerminalFactory;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

/** Giao tiếp APDU với applet Smart Resident Card qua Java Smart Card I/O (PC/SC). */
public final class CardService implements AutoCloseable {

    public static final byte[] AID = {(byte) 0xF0, 0x53, 0x52, 0x43, 0x41, 0x52, 0x44, 0x01};
    private static final int CLA = 0xB0;

    private static final int INS_INIT = 0x01;
    private static final int INS_VERIFY_PIN = 0x02;
    private static final int INS_CHANGE_PIN = 0x03;
    private static final int INS_UNBLOCK_PIN = 0x04;
    private static final int INS_RESET_CARD = 0x05;
    private static final int INS_GET_STATUS = 0x06;
    private static final int INS_GET_CODE = 0x07;
    private static final int INS_LOGOUT = 0x08;
    private static final int INS_WRITE_INFO = 0x10;
    private static final int INS_READ_INFO = 0x11;
    private static final int INS_GET_INFO_LEN = 0x12;

    private static final int CHUNK = 100;
    private static final int INFO_MAX = 480;

    private Card card;
    private CardChannel channel;
    private String readerName;
    private Consumer<String> logger = s -> { };

    /** Nhận log APDU (dữ liệu nhạy cảm như PIN/PUK được ẩn). */
    public void setLogger(Consumer<String> logger) {
        this.logger = logger == null ? s -> { } : logger;
    }

    public static List<String> listReaders() {
        List<String> names = new ArrayList<>();
        try {
            for (CardTerminal t : TerminalFactory.getDefault().terminals().list()) {
                names.add(t.getName());
            }
        } catch (CardException | RuntimeException e) {
            // Không có dịch vụ PC/SC hoặc không có đầu đọc -> danh sách rỗng.
        }
        return names;
    }

    public boolean isConnected() {
        return channel != null;
    }

    public String getReaderName() {
        return readerName;
    }

    public void connect(String reader) throws SmartCardException {
        close();
        try {
            CardTerminal terminal = TerminalFactory.getDefault().terminals().getTerminal(reader);
            if (terminal == null) {
                throw new SmartCardException("Không tìm thấy đầu đọc: " + reader);
            }
            if (!terminal.isCardPresent()) {
                throw new SmartCardException("Chưa có thẻ trong đầu đọc \"" + reader + "\".");
            }
            card = terminal.connect("*");
            channel = card.getBasicChannel();
            readerName = reader;
            logger.accept("ATR: " + HexFormat.of().withUpperCase().formatHex(card.getATR().getBytes()));
            ResponseAPDU r = send(0x00, 0xA4, 0x04, 0x00, AID, -1, "SELECT", false);
            if (r.getSW() != 0x9000) {
                close();
                throw new SmartCardException("Không chọn được applet Smart Resident Card (SW="
                        + String.format("%04X", r.getSW()) + "). Hãy cài applet lên thẻ.", r.getSW());
            }
        } catch (CardException e) {
            close();
            throw new SmartCardException("Lỗi đầu đọc/thẻ: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        if (card != null) {
            try {
                card.disconnect(true);
            } catch (CardException ignored) {
                // bỏ qua
            }
        }
        card = null;
        channel = null;
        readerName = null;
    }

    // ------------------------------------------------------------ nghiệp vụ thẻ

    public CardStatus getStatus() throws SmartCardException {
        byte[] d = ok(transmit(INS_GET_STATUS, 0, 0, null, 5, "GET_STATUS", false));
        if (d.length < 5) {
            throw new SmartCardException("Phản hồi trạng thái không hợp lệ.");
        }
        return new CardStatus(d[0] == 1, d[1] == 1, d[2] & 0xFF, d[3] & 0xFF, d[4] == 1);
    }

    /** Khởi tạo thẻ trống: ghi mã cư dân, PIN và PUK; sau đó xác thực PIN luôn. */
    public void initCard(String code, String pin, String puk) throws SmartCardException {
        byte[] c = code.getBytes(StandardCharsets.US_ASCII);
        checkPin(pin);
        if (c.length == 0 || c.length > 16) {
            throw new SmartCardException("Mã cư dân phải dài 1-16 ký tự.");
        }
        if (puk == null || !puk.matches("\\d{8}")) {
            throw new SmartCardException("PUK phải gồm đúng 8 chữ số.");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(c.length);
        out.writeBytes(c);
        out.write(pin.length());
        out.writeBytes(pin.getBytes(StandardCharsets.US_ASCII));
        out.write(puk.length());
        out.writeBytes(puk.getBytes(StandardCharsets.US_ASCII));
        ok(transmit(INS_INIT, 0, 0, out.toByteArray(), -1, "INIT", true));
        verifyPin(pin);
    }

    public void verifyPin(String pin) throws SmartCardException {
        checkPin(pin);
        ok(transmit(INS_VERIFY_PIN, 0, 0, pin.getBytes(StandardCharsets.US_ASCII), -1, "VERIFY_PIN", true));
    }

    public void changePin(String oldPin, String newPin) throws SmartCardException {
        checkPin(oldPin);
        checkPin(newPin);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(oldPin.length());
        out.writeBytes(oldPin.getBytes(StandardCharsets.US_ASCII));
        out.write(newPin.length());
        out.writeBytes(newPin.getBytes(StandardCharsets.US_ASCII));
        ok(transmit(INS_CHANGE_PIN, 0, 0, out.toByteArray(), -1, "CHANGE_PIN", true));
    }

    public void unblockPin(String puk, String newPin) throws SmartCardException {
        checkPuk(puk);
        checkPin(newPin);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(puk.getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(newPin.getBytes(StandardCharsets.US_ASCII));
        ok(transmit(INS_UNBLOCK_PIN, 0, 0, out.toByteArray(), -1, "UNBLOCK_PIN", true));
    }

    /** Xóa toàn bộ dữ liệu, đưa thẻ về trạng thái trống (cần PUK). */
    public void resetCard(String puk) throws SmartCardException {
        checkPuk(puk);
        ok(transmit(INS_RESET_CARD, 0, 0, puk.getBytes(StandardCharsets.US_ASCII), -1, "RESET_CARD", true));
    }

    public void logout() throws SmartCardException {
        ok(transmit(INS_LOGOUT, 0, 0, null, -1, "LOGOUT", false));
    }

    public String readCode() throws SmartCardException {
        byte[] d = ok(transmit(INS_GET_CODE, 0, 0, null, 16, "GET_CODE", false));
        return new String(d, StandardCharsets.US_ASCII);
    }

    public void writeInfo(ResidentInfo info) throws SmartCardException {
        byte[] data = info.encode().getBytes(StandardCharsets.UTF_8);
        if (data.length > INFO_MAX) {
            throw new SmartCardException("Thông tin quá dài (" + data.length + "/" + INFO_MAX + " byte).");
        }
        int off = 0;
        do {
            int n = Math.min(CHUNK, data.length - off);
            byte[] chunk = new byte[n];
            System.arraycopy(data, off, chunk, 0, n);
            ok(transmit(INS_WRITE_INFO, off == 0 ? 0x00 : 0x01, 0, chunk, -1, "WRITE_INFO", false));
            off += n;
        } while (off < data.length);
    }

    public ResidentInfo readInfo() throws SmartCardException {
        byte[] lenBytes = ok(transmit(INS_GET_INFO_LEN, 0, 0, null, 2, "GET_INFO_LEN", false));
        int total = ((lenBytes[0] & 0xFF) << 8) | (lenBytes[1] & 0xFF);
        if (total == 0) {
            throw new SmartCardException("Thẻ chưa có thông tin cư dân.");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int off = 0;
        while (off < total) {
            int n = Math.min(CHUNK, total - off);
            byte[] part = ok(transmit(INS_READ_INFO, off >> 8, off & 0xFF, null, n, "READ_INFO", false));
            if (part.length == 0) {
                throw new SmartCardException("Thẻ trả về dữ liệu rỗng khi đọc thông tin.");
            }
            out.writeBytes(part);
            off += part.length;
        }
        return ResidentInfo.decode(out.toString(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ APDU cấp thấp

    private ResponseAPDU transmit(int ins, int p1, int p2, byte[] data, int le, String name, boolean secret)
            throws SmartCardException {
        if (channel == null) {
            throw new SmartCardException("Chưa kết nối thẻ. Hãy chọn đầu đọc và bấm \"Kết nối\".");
        }
        try {
            return send(CLA, ins, p1, p2, data, le, name, secret);
        } catch (CardException e) {
            throw new SmartCardException("Lỗi giao tiếp thẻ: " + e.getMessage(), e);
        }
    }

    private ResponseAPDU send(int cla, int ins, int p1, int p2, byte[] data, int le, String name, boolean secret)
            throws CardException {
        CommandAPDU cmd;
        boolean hasData = data != null && data.length > 0;
        if (hasData && le >= 0) {
            cmd = new CommandAPDU(cla, ins, p1, p2, data, le);
        } else if (hasData) {
            cmd = new CommandAPDU(cla, ins, p1, p2, data);
        } else if (le >= 0) {
            cmd = new CommandAPDU(cla, ins, p1, p2, le);
        } else {
            cmd = new CommandAPDU(cla, ins, p1, p2);
        }
        HexFormat hex = HexFormat.of().withUpperCase();
        String shown = secret ? String.format("%02X %02X %02X %02X [%d byte dữ liệu ẩn]",
                cla, ins, p1, p2, hasData ? data.length : 0) : hex.formatHex(cmd.getBytes());
        logger.accept("→ " + name + ": " + shown);
        ResponseAPDU resp = channel.transmit(cmd);
        logger.accept("← SW=" + String.format("%04X", resp.getSW())
                + (resp.getData().length > 0 && !secret ? "  data=" + hex.formatHex(resp.getData()) : ""));
        return resp;
    }

    /** Trả về dữ liệu nếu SW=9000, ngược lại ném lỗi có thông báo tiếng Việt. */
    private byte[] ok(ResponseAPDU r) throws SmartCardException {
        int sw = r.getSW();
        if (sw == 0x9000) {
            return r.getData();
        }
        if ((sw & 0xFFF0) == 0x63C0) {
            throw new SmartCardException("Sai PIN/PUK. Còn " + (sw & 0x0F) + " lần thử.", sw);
        }
        String msg = switch (sw) {
            case 0x6983 -> "PIN/PUK đã bị khóa do nhập sai quá số lần cho phép.";
            case 0x6982 -> "Chưa xác thực PIN.";
            case 0x6985 -> "Trạng thái thẻ không phù hợp (thẻ đã khởi tạo hoặc chưa khởi tạo).";
            case 0x6A84 -> "Bộ nhớ thẻ không đủ.";
            case 0x6700 -> "Độ dài dữ liệu không hợp lệ.";
            case 0x6A80 -> "Dữ liệu không hợp lệ.";
            case 0x6B00 -> "Tham số P1/P2 sai.";
            case 0x6D00 -> "Thẻ không hỗ trợ lệnh này.";
            default -> "Thẻ trả về lỗi SW=" + String.format("%04X", sw);
        };
        throw new SmartCardException(msg, sw);
    }

    // ------------------------------------------------------------ kiểm tra đầu vào

    public static void checkPin(String pin) throws SmartCardException {
        if (pin == null || !pin.matches("\\d{4,8}")) {
            throw new SmartCardException("PIN phải gồm 4-8 chữ số.");
        }
    }

    public static void checkPuk(String puk) throws SmartCardException {
        if (puk == null || !puk.matches("\\d{8}")) {
            throw new SmartCardException("PUK phải gồm đúng 8 chữ số.");
        }
    }
}
