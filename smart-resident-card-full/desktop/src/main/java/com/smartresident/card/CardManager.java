package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Quản lý reader + trạng thái thẻ (máy trạng thái đặc tả 8.3). Singleton {@link #get()}.
 *
 * <p>Luôn có reader ảo {@link SimulatedCardTransport#READER_NAME} (mặc định được chọn) bên cạnh các reader PC/SC thật.
 * Một daemon thread dò ~1 giây phát hiện cắm/rút/reset thẻ; lỗi bất ngờ chuyển sang {@link CardState#ERROR}
 * (xem {@link #lastError()}), không nuốt im lặng. Listener được gọi từ thread nền (UI phải invokeLater).
 * {@link #refresh()}, {@link #select(String)}, {@link #service()} có thể chặn I/O: không gọi từ EDT;
 * {@link #state()}, {@link #readers()}, {@link #selectedReader()} chỉ đọc cache, an toàn từ EDT.
 *
 * <p>Trạng thái: NO_READER (reader đã chọn biến mất/không chọn) · NO_CARD · CARD_DETECTED (thoáng qua, đang SELECT) ·
 * APPLET_SELECTED · PIN_VERIFIED (sau verifyPin thành công; hủy khi RESET_SESSION/rút thẻ/reset/timeout
 * {@link #setPinSessionTimeoutMs(long)}) · CARD_BLOCKED (applet state=BLOCKED, PIN bị khóa, hoặc server báo BLOCKED) ·
 * CARD_REVOKED (server báo thu hồi: {@link #markRevokedByServer(boolean)}) · ERROR.
 */
public final class CardManager {

    /** Trạng thái thẻ theo CSDL (core đặt cho thẻ đang cắm). */
    public enum ServerSideState { NONE, BLOCKED, REVOKED }

    public static final String SIMULATOR_READER = SimulatedCardTransport.READER_NAME;
    private static final Logger LOG = Logger.getLogger("com.smartresident.card.manager");
    private static final long ERROR_RETRY_MS = 3000;

    private static volatile CardManager instance;

    /** Singleton; lần đầu tạo sẽ khởi động thread dò nền (daemon). Không chặn. */
    public static CardManager get() {
        CardManager m = instance;
        if (m == null) {
            synchronized (CardManager.class) {
                m = instance;
                if (m == null) {
                    m = new CardManager(new SimulatedCardTransport(), true);
                    m.startPolling(1000);
                    instance = m;
                }
            }
        }
        return m;
    }

    private final SimulatedCardTransport sim;
    private final boolean usePcsc;
    private final CopyOnWriteArrayList<CardStateListener> listeners = new CopyOnWriteArrayList<>();
    private final ReentrantLock pollLock = new ReentrantLock();
    private final Object stateLock = new Object();
    private final Map<String, CardTransport> transports = new HashMap<>();
    private final Map<String, CardService> services = new HashMap<>();

    private volatile CardState state = CardState.NO_CARD;
    private volatile List<String> readers = List.of(SIMULATOR_READER);
    private volatile String selected = SIMULATOR_READER;
    private volatile AppException lastError;
    private volatile Consumer<String> apduTrace;
    private volatile long pinTimeoutMs = Long.getLong("src.card.pinTimeoutMs", 300_000L);
    private volatile ScheduledExecutorService scheduler;

    // Dưới stateLock
    private boolean appletReady;
    private boolean pinVerified;
    private boolean cardBlocked;
    private ServerSideState serverSide = ServerSideState.NONE;
    private long lastActivity;
    private long lastEpoch = -1;
    private long nextRetryAt;
    private CardInfo lastInfo;

    /** Dùng cho test: không tự khởi động polling; không dùng PC/SC thật nếu usePcsc=false. */
    CardManager(SimulatedCardTransport sim, boolean usePcsc) {
        this.sim = sim;
        this.usePcsc = usePcsc;
        transports.put(SIMULATOR_READER, sim);
        sim.addChangeListener(this::requestPoll);
        state = sim.isCardInserted() ? CardState.CARD_DETECTED : CardState.NO_CARD;
    }

    // ------------------------------------------------------------------ API công khai

    /** Reader ảo (luôn có): insertBlankCard()/insertCard()/removeCard()/reset(). */
    public SimulatedCardTransport simulator() { return sim; }

    /** Danh sách reader (cache từ lần quét gần nhất; reader ảo luôn đứng đầu). */
    public List<String> readers() { return readers; }

    public String selectedReader() { return selected; }

    public CardState state() { return state; }

    /** Lỗi gần nhất khi state=ERROR (null nếu không có). */
    public AppException lastError() { return lastError; }

    /** Thông tin thẻ đọc gần nhất (cache; null nếu chưa đọc/không có thẻ). */
    public CardInfo cardInfo() { synchronized (stateLock) { return lastInfo; } }

    public boolean isPinVerified() { synchronized (stateLock) { return pinVerified; } }

    public void addListener(CardStateListener l) { if (l != null) listeners.add(l); }

    public void removeListener(CardStateListener l) { listeners.remove(l); }

    /** Thời gian tối đa PIN_VERIFIED không hoạt động (ms) trước khi tự RESET_SESSION; mặc định 300000. */
    public void setPinSessionTimeoutMs(long ms) { this.pinTimeoutMs = ms; }

    /** Bật APDU trace (dữ liệu nhạy cảm bị che); null = tắt. */
    public void setApduTrace(Consumer<String> trace) {
        this.apduTrace = trace;
        synchronized (services) {
            services.values().forEach(s -> s.setTrace(trace));
        }
    }

    /** Quét lại reader, xóa lỗi dính và dò trạng thái ngay (đồng bộ; có thể chặn). */
    public void refresh() {
        synchronized (stateLock) {
            nextRetryAt = 0;
            if (state == CardState.ERROR) {
                lastEpoch = -1;
            }
        }
        pollOnce();
    }

    /**
     * Chọn reader (null = bỏ chọn -> NO_READER). Ném READER_NOT_FOUND nếu không có trong danh sách.
     * Có thể chặn: gọi từ thread nền.
     */
    public void select(String reader) {
        pollLock.lock();
        try {
            if (reader != null) {
                scanReaders();
                if (!readers.contains(reader)) {
                    throw new AppException(ErrorCode.READER_NOT_FOUND);
                }
            }
            String old = selected;
            if (reader == null ? old != null : !reader.equals(old)) {
                teardownCardContext();
                closeIfReal(old);
                selected = reader;
            }
        } finally {
            pollLock.unlock();
        }
        pollOnce();
    }

    /**
     * CardService gắn transport của reader đang chọn. Ném READER_NOT_FOUND / CARD_NOT_PRESENT / (lỗi gần nhất) khi
     * chưa dùng được. Đồng bộ, có thể chặn: gọi từ thread nền.
     */
    public CardService service() {
        CardState s = state;
        if (s == CardState.NO_READER || s == CardState.NO_CARD || s == CardState.ERROR) {
            pollOnce();
            s = state;
        }
        switch (s) {
            case NO_READER -> throw new AppException(ErrorCode.READER_NOT_FOUND);
            case NO_CARD -> throw new AppException(ErrorCode.CARD_NOT_PRESENT);
            case ERROR -> {
                AppException e = lastError;
                throw e != null ? new AppException(e.code(), e.getMessage(), e)
                        : new AppException(ErrorCode.CARD_ERROR);
            }
            default -> { }
        }
        String sel = selected;
        CardService svc;
        synchronized (services) {
            svc = sel == null ? null : services.get(sel);
        }
        if (svc == null) {
            throw new AppException(ErrorCode.READER_NOT_FOUND);
        }
        return svc;
    }

    /** Core báo thẻ đang cắm đã bị thu hồi trên server -> CARD_REVOKED (false: bỏ). Tự xóa khi rút/đổi thẻ. */
    public void markRevokedByServer(boolean revoked) {
        setServerSideState(revoked ? ServerSideState.REVOKED : ServerSideState.NONE);
    }

    public void setServerSideState(ServerSideState s) {
        synchronized (stateLock) {
            serverSide = s == null ? ServerSideState.NONE : s;
        }
        recompute();
    }

    /** Khởi động polling nền (daemon). Gọi lặp lại không có tác dụng. */
    public synchronized void startPolling(long periodMs) {
        if (scheduler != null) {
            return;
        }
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "card-poll");
            t.setDaemon(true);
            return t;
        });
        ex.scheduleWithFixedDelay(this::pollOnce, 0, periodMs, TimeUnit.MILLISECONDS);
        scheduler = ex;
    }

    /** Dừng polling và đóng transport PC/SC. */
    public synchronized void shutdown() {
        ScheduledExecutorService ex = scheduler;
        scheduler = null;
        if (ex != null) {
            ex.shutdownNow();
        }
        synchronized (transports) {
            transports.forEach((n, t) -> { if (t != sim) t.close(); });
        }
    }

    // ------------------------------------------------------------------ dò trạng thái

    private void requestPoll() {
        ScheduledExecutorService ex = scheduler;
        if (ex != null) {
            try {
                ex.execute(this::pollOnce);
            } catch (RuntimeException ignored) {
                // đã shutdown
            }
        }
    }

    /** Một chu kỳ dò (đồng bộ). Không bao giờ ném. */
    void pollOnce() {
        pollLock.lock();
        try {
            doPoll();
        } catch (AppException e) {
            handleFailure(e);
        } catch (RuntimeException | LinkageError e) {
            LOG.log(Level.WARNING, "Lỗi không mong đợi khi dò thẻ/đầu đọc", e);
            handleFailure(new AppException(ErrorCode.CARD_ERROR, "Lỗi không mong đợi khi dò thẻ/đầu đọc.", e));
        } finally {
            pollLock.unlock();
        }
    }

    private void doPoll() {
        scanReaders();
        String sel = selected;
        if (sel == null || !readers.contains(sel)) {
            teardownCardContext();
            setState(CardState.NO_READER);
            return;
        }
        CardTransport t = transportFor(sel);
        boolean present = t.isCardPresent();
        if (!present) {
            teardownCardContext();
            setState(CardState.NO_CARD);
            return;
        }
        long ep = t.sessionEpoch();
        boolean detect;
        synchronized (stateLock) {
            if (state == CardState.ERROR) {
                detect = System.currentTimeMillis() >= nextRetryAt;
            } else {
                detect = !appletReady || ep != lastEpoch;
            }
        }
        if (detect) {
            detectCard(t);
            return;
        }
        checkPinTimeout(sel);
    }

    private void detectCard(CardTransport t) {
        synchronized (stateLock) {
            appletReady = false;
            pinVerified = false;
            cardBlocked = false;
            serverSide = ServerSideState.NONE;
            lastInfo = null;
        }
        lastError = null;
        setState(CardState.CARD_DETECTED);
        CardService svc = serviceFor(t);
        try {
            svc.selectApplet();
            synchronized (stateLock) {
                appletReady = true;
                lastEpoch = t.sessionEpoch();
            }
            svc.getCardInfo();   // observer cập nhật blocked + state
            recompute();
        } catch (AppException e) {
            if (e.code() == ErrorCode.APPLET_NOT_SUPPORTED) {
                synchronized (stateLock) {
                    lastEpoch = t.sessionEpoch();
                }
            }
            handleFailure(e);
        }
    }

    private void checkPinTimeout(String sel) {
        boolean expired;
        synchronized (stateLock) {
            expired = appletReady && pinVerified && System.currentTimeMillis() - lastActivity > pinTimeoutMs;
        }
        if (expired) {
            CardService svc;
            synchronized (services) {
                svc = services.get(sel);
            }
            if (svc != null) {
                svc.resetSessionQuietly();
            }
            synchronized (stateLock) {
                pinVerified = false;
            }
            recompute();
        }
    }

    private void scanReaders() {
        List<String> list = new ArrayList<>();
        list.add(SIMULATOR_READER);
        if (usePcsc) {
            for (String n : PcscTransport.listReaders()) {
                if (!list.contains(n)) {
                    list.add(n);
                }
            }
        }
        readers = List.copyOf(list);
    }

    private CardTransport transportFor(String name) {
        synchronized (transports) {
            return transports.computeIfAbsent(name, PcscTransport::new);
        }
    }

    private CardService serviceFor(CardTransport t) {
        synchronized (services) {
            return services.computeIfAbsent(t.readerName(), n -> {
                CardService s = new CardService(t);
                s.setTrace(apduTrace);
                s.setObserver(new Obs(s));
                return s;
            });
        }
    }

    private void closeIfReal(String name) {
        if (name == null || SIMULATOR_READER.equals(name)) {
            return;
        }
        CardTransport t;
        synchronized (transports) {
            t = transports.remove(name);
        }
        synchronized (services) {
            services.remove(name);
        }
        if (t != null) {
            t.close();
        }
    }

    private void teardownCardContext() {
        synchronized (stateLock) {
            appletReady = false;
            pinVerified = false;
            cardBlocked = false;
            serverSide = ServerSideState.NONE;
            lastEpoch = -1;
            lastInfo = null;
        }
        lastError = null;
    }

    private void handleFailure(AppException e) {
        synchronized (stateLock) {
            appletReady = false;
            pinVerified = false;
            cardBlocked = false;
            serverSide = ServerSideState.NONE;
            lastEpoch = -1;
            lastInfo = null;
            nextRetryAt = e.code() == ErrorCode.APPLET_NOT_SUPPORTED
                    ? Long.MAX_VALUE : System.currentTimeMillis() + ERROR_RETRY_MS;
        }
        switch (e.code()) {
            case CARD_NOT_PRESENT -> {
                lastError = null;
                setState(CardState.NO_CARD);
            }
            case READER_NOT_FOUND -> {
                lastError = null;
                setState(CardState.NO_READER);
            }
            default -> {
                lastError = e;
                setState(CardState.ERROR);
            }
        }
    }

    // Gọi dưới stateLock
    private CardState compute() {
        if (serverSide == ServerSideState.REVOKED) {
            return CardState.CARD_REVOKED;
        }
        if (serverSide == ServerSideState.BLOCKED || cardBlocked) {
            return CardState.CARD_BLOCKED;
        }
        return pinVerified ? CardState.PIN_VERIFIED : CardState.APPLET_SELECTED;
    }

    private void recompute() {
        CardState s;
        synchronized (stateLock) {
            if (!appletReady) {
                return;
            }
            s = compute();
        }
        setState(s);
    }

    private void setState(CardState s) {
        boolean changed;
        synchronized (stateLock) {
            changed = state != s;
            state = s;
        }
        if (changed) {
            String reader = selected;
            for (CardStateListener l : listeners) {
                try {
                    l.onCardStateChanged(s, reader);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "CardStateListener ném lỗi", e);
                }
            }
        }
    }

    // ------------------------------------------------------------------ quan sát CardService

    private final class Obs implements CardService.Observer {
        private final CardService svc;

        Obs(CardService svc) { this.svc = svc; }

        private boolean current() {
            String sel = selected;
            synchronized (services) {
                return sel != null && services.get(sel) == svc;
            }
        }

        @Override public void onPinVerified() {
            if (!current()) return;
            synchronized (stateLock) {
                pinVerified = true;
                lastActivity = System.currentTimeMillis();
            }
            recompute();
        }

        @Override public void onSessionLost() {
            if (!current()) return;
            synchronized (stateLock) { pinVerified = false; }
            recompute();
        }

        @Override public void onPinBlocked() {
            if (!current()) return;
            synchronized (stateLock) {
                cardBlocked = true;
                pinVerified = false;
            }
            recompute();
        }

        @Override public void onCardInfo(CardInfo info) {
            if (!current()) return;
            synchronized (stateLock) {
                lastInfo = info;
                cardBlocked = info.state() == Apdu.STATE_BLOCKED
                        || ((info.state() == Apdu.STATE_INITIALIZED || info.state() == Apdu.STATE_ACTIVE)
                        && info.pinTriesLeft() == 0);
                if (info.state() == Apdu.STATE_BLOCKED) {
                    pinVerified = false;
                }
            }
            recompute();
        }

        @Override public void onCardState(int s) {
            if (!current()) return;
            synchronized (stateLock) {
                boolean pinLocked = lastInfo != null && lastInfo.pinTriesLeft() == 0 && s != Apdu.STATE_BLANK;
                cardBlocked = s == Apdu.STATE_BLOCKED || pinLocked;
                if (s == Apdu.STATE_BLOCKED) {
                    pinVerified = false;
                }
            }
            recompute();
        }

        @Override public void onActivity() {
            synchronized (stateLock) { lastActivity = System.currentTimeMillis(); }
        }

        @Override public void onTransportFailure(AppException e) {
            if (current()) {
                handleFailure(e);
            }
        }
    }
}
