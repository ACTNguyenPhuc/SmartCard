package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import javax.smartcardio.Card;
import javax.smartcardio.CardChannel;
import javax.smartcardio.CardException;
import javax.smartcardio.CardTerminal;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.TerminalFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Transport PC/SC thật (javax.smartcardio). Kết nối lười (khi lệnh đầu tiên được gửi), giao thức "*".
 * Việc SELECT applet do {@link CardService} thực hiện (qua {@link CardTransport#sessionEpoch()}).
 * Mất reader / rút thẻ giữa lệnh -> AppException (CARD_NOT_PRESENT / READER_NOT_FOUND), không crash.
 * Mỗi lệnh có timeout cấu hình (mặc định 5000 ms, hoặc -Dsrc.card.timeoutMs=...).
 */
public final class PcscTransport implements CardTransport {

    public static final long DEFAULT_TIMEOUT_MS = Long.getLong("src.card.timeoutMs", 5000L);

    private static volatile String lastListError;

    private final String readerName;
    private volatile long timeoutMs;
    private final ExecutorService io;
    private CardTerminal terminal;
    private Card card;
    private CardChannel channel;
    private long epoch;
    private boolean closed;

    public PcscTransport(String readerName) { this(readerName, DEFAULT_TIMEOUT_MS); }

    public PcscTransport(String readerName, long timeoutMs) {
        this.readerName = readerName;
        this.timeoutMs = timeoutMs;
        this.io = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "pcsc-io-" + readerName);
            t.setDaemon(true);
            return t;
        });
    }

    public void setTimeoutMs(long ms) { this.timeoutMs = ms; }

    /** Danh sách tên reader PC/SC; rỗng nếu không có dịch vụ PC/SC/đầu đọc (không bao giờ ném). */
    public static List<String> listReaders() {
        List<String> names = new ArrayList<>();
        try {
            for (CardTerminal t : TerminalFactory.getDefault().terminals().list()) {
                names.add(t.getName());
            }
            lastListError = null;
        } catch (CardException | RuntimeException | LinkageError e) {
            // SCARD_E_NO_READERS_AVAILABLE / không có dịch vụ PC/SC / thiếu thư viện native: coi như không có reader thật.
            lastListError = e.getClass().getSimpleName();
        }
        return names;
    }

    /** Tên lớp lỗi của lần liệt kê reader gần nhất (null nếu OK) — chỉ để chẩn đoán. */
    public static String lastListError() { return lastListError; }

    @Override
    public String readerName() { return readerName; }

    @Override
    public synchronized long sessionEpoch() { return epoch; }

    @Override
    public synchronized boolean isCardPresent() throws AppException {
        CardTerminal t = terminal();
        try {
            boolean present = t.isCardPresent();
            if (!present && card != null) {
                dropCard();
            }
            return present;
        } catch (CardException e) {
            dropCard();
            terminal = null;
            throw new AppException(ErrorCode.READER_NOT_FOUND, ErrorCode.READER_NOT_FOUND.defaultMessage(), e);
        }
    }

    @Override
    public synchronized byte[] transmit(byte[] apdu) throws AppException {
        if (closed) {
            throw new AppException(ErrorCode.CARD_NOT_PRESENT, "Kênh thẻ đã đóng.");
        }
        connectIfNeeded();
        final CardChannel ch = channel;
        Future<byte[]> f = io.submit(() -> ch.transmit(new CommandAPDU(apdu)).getBytes());
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            dropCard();
            throw new AppException(ErrorCode.CARD_ERROR, "Thẻ không phản hồi (quá thời gian chờ). Hãy rút và cắm lại thẻ.", e);
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.CARD_ERROR, "Thao tác với thẻ bị ngắt.", e);
        } catch (ExecutionException e) {
            dropCard();
            throw classifyFailure(e.getCause());
        }
    }

    private AppException classifyFailure(Throwable cause) {
        // Phân biệt rút thẻ / mất reader / lỗi khác bằng cách hỏi lại trạng thái đầu đọc.
        try {
            CardTerminal t = terminal();
            if (!t.isCardPresent()) {
                return new AppException(ErrorCode.CARD_NOT_PRESENT, ErrorCode.CARD_NOT_PRESENT.defaultMessage(), cause);
            }
        } catch (CardException | AppException e) {
            terminal = null;
            return new AppException(ErrorCode.READER_NOT_FOUND, ErrorCode.READER_NOT_FOUND.defaultMessage(), cause);
        }
        return new AppException(ErrorCode.CARD_ERROR, "Lỗi giao tiếp với thẻ. Hãy thử rút và cắm lại thẻ.", cause);
    }

    private CardTerminal terminal() throws AppException {
        if (terminal != null) {
            return terminal;
        }
        try {
            CardTerminal t = TerminalFactory.getDefault().terminals().getTerminal(readerName);
            if (t == null) {
                throw new AppException(ErrorCode.READER_NOT_FOUND);
            }
            terminal = t;
            return t;
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.READER_NOT_FOUND, ErrorCode.READER_NOT_FOUND.defaultMessage(), e);
        }
    }

    private void connectIfNeeded() throws AppException {
        if (card != null && channel != null) {
            return;
        }
        CardTerminal t = terminal();
        try {
            if (!t.isCardPresent()) {
                throw new AppException(ErrorCode.CARD_NOT_PRESENT);
            }
            card = t.connect("*");
            channel = card.getBasicChannel();
        } catch (CardException e) {
            dropCard();
            terminal = null;
            throw new AppException(ErrorCode.CARD_ERROR, "Không kết nối được tới thẻ trong đầu đọc.", e);
        }
    }

    private void dropCard() {
        Card c = card;
        card = null;
        channel = null;
        epoch++;
        if (c != null) {
            try {
                c.disconnect(false);
            } catch (CardException | RuntimeException ignored) {
                // thẻ/đầu đọc đã mất: không còn gì để giải phóng
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        Card c = card;
        card = null;
        channel = null;
        epoch++;
        if (c != null) {
            try {
                c.disconnect(true); // reset thẻ: xóa PIN session trên applet
            } catch (CardException | RuntimeException ignored) {
                // đã mất kết nối
            }
        }
        io.shutdownNow();
    }
}
