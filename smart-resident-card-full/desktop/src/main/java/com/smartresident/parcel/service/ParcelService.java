package com.smartresident.parcel.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.SignedPayment;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.parcel.model.*;
import com.smartresident.parcel.repo.ParcelRepository;
import com.smartresident.parcel.repo.ParcelRepository.CardRef;
import com.smartresident.parcel.repo.ParcelRepository.Core;
import com.smartresident.parcel.repo.ParcelRepository.ResidentRef;
import com.smartresident.parcel.repo.ParcelRepository.SignatureRef;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bưu phẩm (FR-21, FR-22). Mọi phương thức gọi {@code Guard.require} trước tiên. Không giữ state (dùng {@link Db} tĩnh).
 *
 * <p><b>Quyền:</b> xem/tra cứu = PARCEL_VIEW; tiếp nhận / xử lý NEEDS_REVIEW = PARCEL_CREATE; bàn giao + ủy quyền = PARCEL_HANDOVER;
 * hoàn tác = PARCEL_UNDO (Manager/Admin, kèm lý do).
 *
 * <p><b>Cấu hình (app_setting):</b> {@code parcel.handover_requires_signature} (mặc định true khi thiếu: bàn giao phải có chữ ký
 * số PARCEL_HANDOVER của thẻ), {@code parcel.duplicate_tracking_policy} (WARN | REJECT, xem {@link #receive}).
 *
 * <p><b>Bàn giao</b> chỉ qua thẻ: người nhận phải là chủ bưu phẩm hoặc cư dân được ủy quyền còn hiệu lực. Người ngoài được
 * ghi ủy quyền theo tên nhưng chưa thể nhận bằng thẻ (chưa hỗ trợ bàn giao không thẻ).
 */
public class ParcelService {

    public static final String SETTING_REQUIRE_SIGNATURE = "parcel.handover_requires_signature";
    public static final String SETTING_DUP_POLICY = "parcel.duplicate_tracking_policy";

    /** Kết quả xác thực thẻ chỉ có giá trị bàn giao trong khoảng này (kiểm lại bằng card_challenge đã dùng). */
    private static final int AUTH_PROOF_WINDOW_SECONDS = 600;
    private static final Pattern TRACKING = Pattern.compile("[\\p{L}\\p{N}._/\\-]{3,60}");

    private CardAuthFlow flow;   // tạo muộn: không đụng CardManager khi chỉ dùng tiếp nhận/tra cứu

    public ParcelService() {}

    /** Dùng CardAuthFlow chỉ định (test với thẻ ảo/CardService cố định). */
    public ParcelService(CardAuthFlow flow) { this.flow = flow; }

    private synchronized CardAuthFlow flow() {
        if (flow == null) flow = new CardAuthFlow();
        return flow;
    }

    // ================================================================== FR-21 tiếp nhận

    /**
     * Tiếp nhận bưu phẩm: tạo RECEIVED (đã xác định cư dân) hoặc NEEDS_REVIEW (residentId == null), lưu người tiếp nhận.
     *
     * <p>Chính sách mã vận đơn trùng (không phân biệt hoa thường): nếu đã có bưu phẩm cùng mã còn RECEIVED/NEEDS_REVIEW
     * -> CONFLICT (luôn từ chối). Nếu chỉ trùng bưu phẩm đã DELIVERED/RETURNED: {@code parcel.duplicate_tracking_policy}=REJECT
     * -> CONFLICT; WARN (mặc định) -> chấp nhận kèm cảnh báo trong {@link ReceiveResult#warnings()}.
     */
    public ReceiveResult receive(ParcelInput in) {
        Session s = Guard.require(Permission.PARCEL_CREATE);
        if (in == null) throw invalid("Thiếu dữ liệu tiếp nhận bưu phẩm.");
        String tracking = text(in.trackingCode(), 60, "Mã vận đơn", true);
        if (tracking == null || !TRACKING.matcher(tracking).matches()) {
            throw invalid("Mã vận đơn không hợp lệ (3–60 ký tự chữ/số, không chứa khoảng trắng).");
        }
        tracking = tracking.toUpperCase(Locale.ROOT);
        String courier = text(in.courier(), 50, "Đơn vị giao", false);
        String recipient = text(in.recipientName(), 150, "Người nhận", false);
        String note = text(in.note(), 1000, "Ghi chú", false);
        LocalDateTime receivedAt = in.receivedAt() == null ? LocalDateTime.now() : in.receivedAt();
        if (receivedAt.isAfter(LocalDateTime.now().plusMinutes(5))) throw invalid("Thời điểm nhận không được ở tương lai.");

        final String trk = tracking;
        return Db.tx(c -> {
            UUID residentId = in.residentId();
            UUID apartmentId = in.apartmentId();
            String name = recipient;
            if (residentId != null) {
                ResidentRef r = ParcelRepository.findResident(c, residentId);
                if (r == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
                if (!"ACTIVE".equals(r.status())) throw invalid("Cư dân " + r.code() + " không ở trạng thái hoạt động.");
                if (apartmentId == null) apartmentId = r.apartmentId();
                else if (r.apartmentId() != null && !r.apartmentId().equals(apartmentId)) {
                    throw invalid("Căn hộ không khớp với căn hộ của cư dân " + r.code() + ".");
                }
                if (name == null) name = r.fullName();
            } else if (apartmentId != null && !ParcelRepository.apartmentExists(c, apartmentId)) {
                throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy căn hộ.");
            }

            ParcelRepository.lockTracking(c, trk);
            List<String> warnings = new ArrayList<>();
            String policy = String.valueOf(ConfigService.read(c, SETTING_DUP_POLICY)).trim().toUpperCase(Locale.ROOT);
            for (String[] ex : ParcelRepository.findByTracking(c, trk)) {
                boolean open = ParcelStatus.RECEIVED.equals(ex[1]) || ParcelStatus.NEEDS_REVIEW.equals(ex[1]);
                if (open) {
                    throw new AppException(ErrorCode.CONFLICT, "Mã vận đơn " + trk + " đã được tiếp nhận (" + ex[0] + ", " + ex[1] + ").");
                }
                if ("REJECT".equals(policy)) {
                    throw new AppException(ErrorCode.CONFLICT, "Mã vận đơn " + trk + " đã từng được ghi nhận (" + ex[0] + ", " + ex[1] + ").");
                }
                warnings.add("Mã vận đơn " + trk + " đã từng xuất hiện ở bưu phẩm " + ex[0] + " (" + ex[1] + ").");
            }

            String status = residentId == null ? ParcelStatus.NEEDS_REVIEW : ParcelStatus.RECEIVED;
            UUID id = ParcelRepository.insert(c, trk, courier, residentId, apartmentId, name, status, receivedAt, s.userId(), note);
            ParcelRow row = ParcelRepository.findRow(c, id);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("tracking", trk);
            d.put("status", status);
            d.put("courier", courier);
            d.put("resident", row.residentCode());
            d.put("apartment", row.apartmentCode());
            d.put("warnings", warnings.size());
            Audit.log(c, "PARCEL_RECEIVE", "PARCEL", row.parcelCode(), Audit.SUCCESS, d);
            return new ReceiveResult(row, warnings);
        });
    }

    /** Gán cư dân cho bưu phẩm NEEDS_REVIEW (người dùng đã xác định được chủ) và đưa về RECEIVED. */
    public ParcelRow resolveReview(UUID parcelId, UUID residentId, UUID apartmentId) {
        Guard.require(Permission.PARCEL_CREATE);
        if (parcelId == null || residentId == null) throw invalid("Thiếu bưu phẩm hoặc cư dân.");
        return Db.tx(c -> {
            Core p = ParcelRepository.lock(c, parcelId);
            if (p == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
            if (!ParcelStatus.NEEDS_REVIEW.equals(p.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Chỉ xử lý được bưu phẩm đang NEEDS_REVIEW.");
            }
            ResidentRef r = ParcelRepository.findResident(c, residentId);
            if (r == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
            if (!"ACTIVE".equals(r.status())) throw invalid("Cư dân " + r.code() + " không ở trạng thái hoạt động.");
            UUID apt = apartmentId != null ? apartmentId : r.apartmentId();
            if (apartmentId != null && !ParcelRepository.apartmentExists(c, apartmentId)) {
                throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy căn hộ.");
            }
            ParcelRepository.resolveReview(c, parcelId, residentId, apt, r.fullName());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("resident", r.code());
            Audit.log(c, "PARCEL_REVIEW_RESOLVE", "PARCEL", p.parcelCode(), Audit.SUCCESS, d);
            return ParcelRepository.findRow(c, parcelId);
        });
    }

    // ================================================================== tra cứu

    /** Tìm kiếm phân trang (mới nhất trước). */
    public Page<ParcelRow> search(ParcelFilter f, int page, int pageSize) {
        Guard.require(Permission.PARCEL_VIEW);
        ParcelFilter flt = f == null ? ParcelFilter.none() : f;
        String st = normStatus(flt.status());
        if (st != null && !ParcelStatus.ALL.contains(st)) throw invalid("Trạng thái bưu phẩm không hợp lệ.");
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> ParcelRepository.search(c, st == null ? null : List.of(st), flt.keyword(), flt.from(), flt.to(), false, pg, size));
    }

    /** Hàng đợi chờ xử lý: RECEIVED + NEEDS_REVIEW, cũ nhất trước. */
    public Page<ParcelRow> pending(int page, int pageSize) {
        Guard.require(Permission.PARCEL_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> ParcelRepository.search(c, List.of(ParcelStatus.RECEIVED, ParcelStatus.NEEDS_REVIEW), null, null, null, true, pg, size));
    }

    /** Chi tiết + lịch sử bàn giao (gồm REJECTED/UNDONE) + ủy quyền áp dụng. */
    public ParcelDetail detail(UUID parcelId) {
        Guard.require(Permission.PARCEL_VIEW);
        if (parcelId == null) throw invalid("Thiếu mã bưu phẩm.");
        return Db.tx(c -> {
            ParcelRow row = ParcelRepository.findRow(c, parcelId);
            if (row == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
            return new ParcelDetail(row, ParcelRepository.handovers(c, parcelId),
                    ParcelRepository.authorizationsForParcel(c, parcelId, row.residentId()));
        });
    }

    /** Gợi ý cư dân ACTIVE (theo tên/mã/căn hộ) cho form tiếp nhận / ủy quyền. */
    public List<ResidentOption> lookupResidents(String keyword, int limit) {
        Guard.requireAny(Permission.PARCEL_CREATE, Permission.PARCEL_HANDOVER, Permission.RESIDENT_LOOKUP);
        int n = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        return Db.tx(c -> ParcelRepository.lookupResidents(c, keyword, n));
    }

    /** Gợi ý căn hộ ACTIVE theo mã. */
    public List<ApartmentOption> lookupApartments(String keyword, int limit) {
        Guard.requireAny(Permission.PARCEL_CREATE, Permission.PARCEL_HANDOVER, Permission.RESIDENT_LOOKUP);
        int n = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        return Db.tx(c -> ParcelRepository.lookupApartments(c, keyword, n));
    }

    /** Bàn giao có yêu cầu chữ ký số không (app_setting parcel.handover_requires_signature; mặc định true). */
    public boolean signatureRequired() {
        Guard.require(Permission.PARCEL_VIEW);
        return Db.tx(ParcelService::requiresSignature);
    }

    // ================================================================== FR-22 bàn giao

    /**
     * Luồng đầy đủ với thẻ thật/ảo: kiểm bưu phẩm RECEIVED -> {@link CardAuthFlow#authenticate} (PIN + chữ ký challenge,
     * Operation.PARCEL_HANDOVER) -> nếu cấu hình yêu cầu chữ ký: {@link CardAuthFlow#signTransaction} ký payload bàn giao
     * (transaction_id = mã bưu phẩm, reference = mã BP; thẻ nhận PIN lần hai) -> {@link #handover}.
     * Chạy đồng bộ có APDU/DB: gọi từ thread nền. {@code pin} luôn bị xóa sau khi dùng.
     */
    public HandoverResult handoverWithCard(UUID parcelId, char[] pin) {
        char[] p1 = null, p2 = null;
        try {
            Guard.require(Permission.PARCEL_HANDOVER);
            if (parcelId == null) throw invalid("Thiếu mã bưu phẩm.");
            if (pin == null || pin.length == 0) throw invalid("Chưa nhập PIN.");
            Object[] pre = Db.tx(c -> {
                Core p = ParcelRepository.lock(c, parcelId);
                if (p == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
                if (!ParcelStatus.RECEIVED.equals(p.status())) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Bưu phẩm " + p.parcelCode() + " không ở trạng thái chờ bàn giao ("
                            + p.status() + ").");
                }
                return new Object[] {p.parcelCode(), requiresSignature(c)};
            });
            String code = (String) pre[0];
            boolean needSig = (Boolean) pre[1];
            p1 = pin.clone();
            p2 = needSig ? pin.clone() : null;
            CardAuthResult auth = flow().authenticate(Operation.PARCEL_HANDOVER, p1);
            SignedPayment signed = null;
            if (needSig) {
                CanonicalPayload payload = new CanonicalPayload().transactionId(parcelId).cardId(auth.cardId()).reference(code);
                signed = flow().signTransaction(Operation.PARCEL_HANDOVER, payload, p2);
            }
            return handover(parcelId, auth, signed);
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
            if (p1 != null) Arrays.fill(p1, '\0');
            if (p2 != null) Arrays.fill(p2, '\0');
        }
    }

    /**
     * Bàn giao với bằng chứng thẻ đã có. Điều kiện (mọi vi phạm sau khi tìm thấy bưu phẩm -> ghi parcel_handover REJECTED
     * + audit PARCEL_HANDOVER DENIED rồi ném AppException; không đổi trạng thái bưu phẩm):
     * <ul>
     *   <li>bưu phẩm RECEIVED (mỗi bưu phẩm chỉ bàn giao thành công một lần);</li>
     *   <li>{@code auth}: xác thực chủ thẻ (operation PARCEL_HANDOVER), còn hạn ({@code validUntil}) và có challenge tương ứng
     *       đã dùng trong DB; thẻ ACTIVE (CARD_BLOCKED/CARD_REVOKED nếu không); cư dân của thẻ khớp;</li>
     *   <li>người nhận = chủ bưu phẩm, hoặc cư dân có ủy quyền ACTIVE còn hiệu lực;</li>
     *   <li>chữ ký {@code signed} (từ {@link CardAuthFlow#signTransaction}) bắt buộc nếu cấu hình bật; nếu có thì phải VERIFIED,
     *       cùng thẻ, operation PARCEL_HANDOVER, transaction_id = mã bưu phẩm, reference = mã BP, chưa dùng cho lần bàn giao khác.</li>
     * </ul>
     * Thành công (cùng một transaction): parcel DELIVERED + parcel_handover SUCCESS (thẻ, chữ ký, người bàn giao) + audit.
     * Cần PARCEL_HANDOVER.
     */
    public HandoverResult handover(UUID parcelId, CardAuthResult auth, SignedPayment signed) {
        Session s = Guard.require(Permission.PARCEL_HANDOVER);
        if (parcelId == null) throw invalid("Thiếu mã bưu phẩm.");
        if (auth == null || auth.cardId() == null) throw invalid("Thiếu kết quả xác thực thẻ.");
        Outcome o = Db.tx(c -> doHandover(c, s, parcelId, auth, signed));
        if (o.error != null) throw o.error;
        return o.ok;
    }

    private static final class Outcome { HandoverResult ok; AppException error; }

    private record Reject(ErrorCode code, String message, String reason) {}

    private static final class Proof { UUID authorizationId; UUID signatureId; }

    private Outcome doHandover(java.sql.Connection c, Session s, UUID parcelId, CardAuthResult auth, SignedPayment signed) throws SQLException {
        Core p = ParcelRepository.lock(c, parcelId);
        if (p == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
        CardRef card = ParcelRepository.findCard(c, auth.cardId());
        Proof proof = new Proof();
        Reject rj = evaluate(c, p, auth, card, signed, proof);
        Outcome out = new Outcome();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("card", card == null ? null : card.cardNumber());
        d.put("parcelStatus", p.status());
        if (rj != null) {
            ParcelRepository.insertHandover(c, parcelId, card == null ? null : card.residentId(), null,
                    card == null ? null : card.cardId(), null, ParcelStatus.HANDOVER_REJECTED, rj.message(), s.userId(), null);
            d.put("reason", rj.reason());
            d.put("errorCode", rj.code().name());
            AppException ex = new AppException(rj.code(), rj.message());
            d.put("correlationRef", ex.correlationId());
            Audit.logCritical(c, "PARCEL_HANDOVER", "PARCEL", p.parcelCode(), Audit.DENIED, d);
            out.error = ex;
            return out;
        }
        ParcelRepository.markDelivered(c, parcelId);
        UUID handoverId = ParcelRepository.insertHandover(c, parcelId, card.residentId(), proof.authorizationId, card.cardId(),
                proof.signatureId, ParcelStatus.HANDOVER_SUCCESS, null, s.userId(), null);
        d.put("receiverResident", card.residentId().toString());
        d.put("viaAuthorization", proof.authorizationId != null);
        d.put("signatureId", proof.signatureId == null ? null : proof.signatureId.toString());
        Audit.logCritical(c, "PARCEL_HANDOVER", "PARCEL", p.parcelCode(), Audit.SUCCESS, d);
        out.ok = new HandoverResult(ParcelRepository.findRow(c, parcelId), handoverId, proof.authorizationId != null, proof.signatureId);
        return out;
    }

    private Reject evaluate(java.sql.Connection c, Core p, CardAuthResult auth, CardRef card, SignedPayment signed, Proof proof) throws SQLException {
        if (!ParcelStatus.RECEIVED.equals(p.status())) {
            String why = ParcelStatus.DELIVERED.equals(p.status()) ? "Bưu phẩm đã được bàn giao; mỗi bưu phẩm chỉ bàn giao thành công một lần."
                    : ParcelStatus.NEEDS_REVIEW.equals(p.status()) ? "Bưu phẩm chưa xác định được cư dân (NEEDS_REVIEW), cần xử lý trước khi bàn giao."
                    : "Bưu phẩm không ở trạng thái chờ bàn giao (" + p.status() + ").";
            return new Reject(ErrorCode.INVALID_STATE, why, "PARCEL_NOT_RECEIVED");
        }
        if (!auth.holderAuthenticated() || auth.operation() != Operation.PARCEL_HANDOVER) {
            return new Reject(ErrorCode.INVALID_STATE, "Kết quả xác thực thẻ không hợp lệ cho bàn giao (cần PIN + chữ ký, thao tác PARCEL_HANDOVER).", "AUTH_INVALID");
        }
        if (!auth.isValidNow()) {
            return new Reject(ErrorCode.CHALLENGE_EXPIRED, "Phiên xác thực thẻ đã hết hạn. Hãy xác thực lại.", "AUTH_EXPIRED");
        }
        if (card == null) {
            return new Reject(ErrorCode.CARD_MISMATCH, "Thẻ không có trong hệ thống.", "CARD_UNKNOWN");
        }
        if ("BLOCKED".equals(card.status())) return new Reject(ErrorCode.CARD_BLOCKED, ErrorCode.CARD_BLOCKED.defaultMessage(), "CARD_BLOCKED");
        if ("REVOKED".equals(card.status())) return new Reject(ErrorCode.CARD_REVOKED, ErrorCode.CARD_REVOKED.defaultMessage(), "CARD_REVOKED");
        if (!"ACTIVE".equals(card.status())) {
            return new Reject(ErrorCode.INVALID_STATE, "Thẻ không ở trạng thái ACTIVE (" + card.status() + ").", "CARD_NOT_ACTIVE");
        }
        if (auth.residentId() != null && !auth.residentId().equals(card.residentId())) {
            return new Reject(ErrorCode.CARD_MISMATCH, "Kết quả xác thực không khớp cư dân của thẻ.", "AUTH_MISMATCH");
        }
        if (!ParcelRepository.recentAuthentication(c, card.cardId(), AUTH_PROOF_WINDOW_SECONDS)) {
            return new Reject(ErrorCode.INVALID_STATE, "Không tìm thấy xác thực thẻ gần đây cho bàn giao. Hãy xác thực lại.", "AUTH_NOT_FOUND");
        }
        // người nhận: chủ bưu phẩm hoặc người được ủy quyền
        if (p.residentId() != null && p.residentId().equals(card.residentId())) {
            proof.authorizationId = null;
        } else {
            UUID az = ParcelRepository.activeAuthorizationFor(c, p.residentId(), card.residentId(), p.parcelId());
            if (az == null) {
                return new Reject(ErrorCode.CARD_MISMATCH,
                        "Người nhận không khớp với chủ bưu phẩm và không có ủy quyền còn hiệu lực.", "RECEIVER_MISMATCH");
            }
            proof.authorizationId = az;
        }
        // chữ ký số
        boolean required = requiresSignature(c);
        if (signed == null) {
            if (required) return new Reject(ErrorCode.SIGNATURE_INVALID, "Bàn giao yêu cầu chữ ký số của thẻ nhưng chưa có chữ ký.", "SIGNATURE_MISSING");
        } else {
            SignatureRef sg = ParcelRepository.findSignature(c, signed.signatureId());
            boolean ok = sg != null && "VERIFIED".equals(sg.verifyStatus()) && "PARCEL_HANDOVER".equals(sg.operation())
                    && card.cardId().equals(sg.cardId()) && p.parcelId().equals(sg.transactionId())
                    && sg.recent() && !sg.alreadyUsed() && sg.payload() != null;
            if (ok) {
                try {
                    String ref = CanonicalPayload.parse(sg.payload()).getReference();
                    ok = p.parcelCode().equals(ref);
                } catch (AppException e) {
                    ok = false;
                }
            }
            if (!ok) {
                return new Reject(ErrorCode.SIGNATURE_INVALID, "Chữ ký số bàn giao không hợp lệ hoặc không khớp bưu phẩm/thẻ.", "SIGNATURE_INVALID");
            }
            proof.signatureId = sg.signatureId();
        }
        return null;
    }

    private static boolean requiresSignature(java.sql.Connection c) throws SQLException {
        String v = ConfigService.read(c, SETTING_REQUIRE_SIGNATURE);
        if (v == null) v = ConfigService.read(c, "parcel.handover_signature");
        return v == null || !(v.trim().equalsIgnoreCase("false") || v.trim().equals("0"));
    }

    // ================================================================== hoàn tác

    /**
     * Hoàn tác bàn giao (PARCEL_UNDO: Manager/Admin; lý do bắt buộc): DELIVERED -> RECEIVED, bản ghi SUCCESS -> UNDONE
     * (kèm người, thời điểm, lý do). Sau đó có thể bàn giao lại. Audit PARCEL_HANDOVER_UNDO.
     */
    public ParcelRow undoHandover(UUID parcelId, String reason) {
        Session s = Guard.require(Permission.PARCEL_UNDO);
        if (parcelId == null) throw invalid("Thiếu mã bưu phẩm.");
        String why = text(reason, 500, "Lý do hoàn tác", true);
        if (why == null) throw invalid("Phải nhập lý do hoàn tác.");
        return Db.tx(c -> {
            Core p = ParcelRepository.lock(c, parcelId);
            if (p == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
            if (!ParcelStatus.DELIVERED.equals(p.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Chỉ hoàn tác được bưu phẩm đã bàn giao (DELIVERED).");
            }
            int n = ParcelRepository.undoHandover(c, parcelId, s.userId(), why);
            if (n != 1) throw new AppException(ErrorCode.INVALID_STATE, "Không tìm thấy bản ghi bàn giao thành công để hoàn tác.");
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("reason", why);
            Audit.logCritical(c, "PARCEL_HANDOVER_UNDO", "PARCEL", p.parcelCode(), Audit.SUCCESS, d);
            return ParcelRepository.findRow(c, parcelId);
        });
    }

    // ================================================================== ủy quyền

    /** Tạo ủy quyền nhận bưu phẩm (PARCEL_HANDOVER). Xem {@link AuthorizationInput}. */
    public ParcelAuthorization addAuthorization(AuthorizationInput in) {
        Session s = Guard.require(Permission.PARCEL_HANDOVER);
        if (in == null) throw invalid("Thiếu dữ liệu ủy quyền.");
        if (in.validUntil() == null || !in.validUntil().isAfter(LocalDateTime.now())) {
            throw invalid("Thời hạn ủy quyền phải ở tương lai.");
        }
        String name = text(in.delegateName(), 150, "Tên người được ủy quyền", false);
        String phone = text(in.delegatePhone(), 20, "Điện thoại", false);
        String idNo = text(in.delegateIdNumber(), 30, "Giấy tờ", false);
        String note = text(in.note(), 500, "Ghi chú", false);
        if (in.delegateResidentId() == null && name == null) throw invalid("Cần chỉ định người được ủy quyền (cư dân hoặc tên).");
        return Db.tx(c -> {
            UUID owner = in.residentId();
            String parcelCode = null;
            if (in.parcelId() != null) {
                ParcelRow pr = ParcelRepository.findRow(c, in.parcelId());
                if (pr == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
                if (pr.residentId() == null) throw invalid("Bưu phẩm chưa xác định cư dân nên chưa thể ủy quyền.");
                if (owner != null && !owner.equals(pr.residentId())) throw invalid("Người ủy quyền không phải chủ bưu phẩm.");
                if (!ParcelStatus.RECEIVED.equals(pr.status())) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Chỉ ủy quyền được cho bưu phẩm đang chờ nhận (RECEIVED).");
                }
                owner = pr.residentId();
                parcelCode = pr.parcelCode();
            }
            if (owner == null) throw invalid("Thiếu người ủy quyền (cư dân hoặc bưu phẩm).");
            ResidentRef ro = ParcelRepository.findResident(c, owner);
            if (ro == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân ủy quyền.");
            if (!"ACTIVE".equals(ro.status())) throw invalid("Cư dân ủy quyền không ở trạng thái hoạt động.");
            String delegateName = name;
            if (in.delegateResidentId() != null) {
                if (in.delegateResidentId().equals(owner)) throw invalid("Không thể ủy quyền cho chính mình.");
                ResidentRef rd = ParcelRepository.findResident(c, in.delegateResidentId());
                if (rd == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân được ủy quyền.");
                if (!"ACTIVE".equals(rd.status())) throw invalid("Cư dân được ủy quyền không ở trạng thái hoạt động.");
                if (delegateName == null) delegateName = rd.fullName();
            }
            UUID id = ParcelRepository.insertAuthorization(c, owner, in.delegateResidentId(), delegateName, phone, idNo,
                    in.parcelId(), in.validUntil(), note, s.userId());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("owner", ro.code());
            d.put("parcel", parcelCode);
            d.put("delegateIsResident", in.delegateResidentId() != null);
            d.put("validUntil", in.validUntil().toString());
            Audit.log(c, "PARCEL_AUTHORIZATION_ADD", "PARCEL_AUTHORIZATION", id.toString(), Audit.SUCCESS, d);
            return ParcelRepository.findAuthorization(c, id);
        });
    }

    /** Thu hồi một ủy quyền đang ACTIVE (PARCEL_HANDOVER). */
    public void revokeAuthorization(UUID authorizationId) {
        Guard.require(Permission.PARCEL_HANDOVER);
        if (authorizationId == null) throw invalid("Thiếu mã ủy quyền.");
        Db.txVoid(c -> {
            ParcelAuthorization a = ParcelRepository.findAuthorization(c, authorizationId);
            if (a == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy ủy quyền.");
            if (ParcelRepository.revokeAuthorization(c, authorizationId) != 1) {
                throw new AppException(ErrorCode.INVALID_STATE, "Ủy quyền không còn ở trạng thái ACTIVE.");
            }
            Audit.log(c, "PARCEL_AUTHORIZATION_REVOKE", "PARCEL_AUTHORIZATION", authorizationId.toString(), Audit.SUCCESS, null);
        });
    }

    /** Ủy quyền của một cư dân (activeOnly: chỉ ACTIVE còn hiệu lực). */
    public List<ParcelAuthorization> authorizations(UUID residentId, boolean activeOnly) {
        Guard.require(Permission.PARCEL_VIEW);
        if (residentId == null) throw invalid("Thiếu cư dân.");
        return Db.tx(c -> ParcelRepository.authorizationsOfResident(c, residentId, activeOnly));
    }

    // ================================================================== nội bộ

    private static AppException invalid(String msg) { return new AppException(ErrorCode.VALIDATION_ERROR, msg); }

    private static String normStatus(String status) {
        return status == null || status.isBlank() || status.equalsIgnoreCase("ALL") ? null : status.trim().toUpperCase(Locale.ROOT);
    }

    /** Trim; rỗng -> null (hoặc lỗi nếu required); quá dài -> lỗi. */
    private static String text(String s, int max, String label, boolean required) {
        String t = s == null ? null : s.trim();
        if (t != null && t.isEmpty()) t = null;
        if (t == null) {
            if (required) throw invalid(label + " không được để trống.");
            return null;
        }
        if (t.length() > max) throw invalid(label + " quá dài (tối đa " + max + " ký tự).");
        return t;
    }
}
