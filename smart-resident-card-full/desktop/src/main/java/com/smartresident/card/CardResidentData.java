package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Thông tin cư dân ghi trên thẻ (lấy từ CSDL). Đóng gói thành blob TLV UTF-8 ({@code 'S' 'R' ver | tag len value ...}); thẻ mã hóa
 * AES-128-CBC rồi mới lưu (applet, INS 0x80–0x85). Chỉ đọc ra được khi có PIN chủ thẻ.
 *
 * <p>Các trường tương ứng yêu cầu đề tài (mã định danh, họ tên, ngày sinh, quê quán→căn hộ/giấy tờ, ...): maCuDan, hoTen, ngaySinh,
 * soGiayTo (CCCD), điện thoại, email, quan hệ với chủ hộ, căn hộ.
 */
public record CardResidentData(String code, String fullName, String dateOfBirth, String idNumber, String phone,
                               String email, String relation, String apartment) {

    private static final int VERSION = 1;
    // tag -> số byte UTF-8 tối đa
    private static final int[] TAGS = {1, 2, 3, 4, 5, 6, 7, 8};
    private static final int[] MAX = {20, 120, 10, 30, 20, 60, 30, 40};
    private static final String[] NAMES = {"Mã cư dân", "Họ tên", "Ngày sinh", "Số giấy tờ", "Điện thoại", "Email", "Quan hệ", "Căn hộ"};

    /** Đóng gói; ném VALIDATION_ERROR nếu một trường quá dài hoặc thiếu mã/họ tên. */
    public byte[] encode() {
        String[] v = values();
        if (isBlank(v[0]) || isBlank(v[1])) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã cư dân hoặc họ tên nên không ghi được lên thẻ.");
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write('S');
        o.write('R');
        o.write(VERSION);
        for (int i = 0; i < TAGS.length; i++) {
            if (isBlank(v[i])) continue;
            byte[] b = v[i].trim().getBytes(StandardCharsets.UTF_8);
            if (b.length > MAX[i]) {
                throw new AppException(ErrorCode.VALIDATION_ERROR,
                        NAMES[i] + " quá dài để ghi lên thẻ (" + b.length + " byte, tối đa " + MAX[i] + ").");
            }
            o.write(TAGS[i]);
            o.write(b.length);
            o.write(b, 0, b.length);
        }
        byte[] out = o.toByteArray();
        if (out.length > Apdu.INFO_MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thông tin cư dân quá lớn để ghi lên thẻ.");
        }
        return out;
    }

    /** Giải mã blob đọc từ thẻ (sau khi thẻ đã giải mã AES). */
    public static CardResidentData decode(byte[] b) {
        if (b == null || b.length < 3 || b[0] != 'S' || b[1] != 'R' || (b[2] & 0xFF) != VERSION) {
            throw new AppException(ErrorCode.CARD_ERROR, "Thông tin trên thẻ sai định dạng.");
        }
        String[] v = new String[TAGS.length];
        int p = 3;
        while (p < b.length) {
            if (p + 2 > b.length) throw new AppException(ErrorCode.CARD_ERROR, "Thông tin trên thẻ bị cắt cụt.");
            int tag = b[p] & 0xFF;
            int len = b[p + 1] & 0xFF;
            p += 2;
            if (p + len > b.length) throw new AppException(ErrorCode.CARD_ERROR, "Thông tin trên thẻ bị cắt cụt.");
            for (int i = 0; i < TAGS.length; i++) {
                if (TAGS[i] == tag) v[i] = new String(Arrays.copyOfRange(b, p, p + len), StandardCharsets.UTF_8);
            }
            p += len;
        }
        return new CardResidentData(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]);
    }

    /** Nhãn hiển thị + giá trị (null → "—"), theo thứ tự trường. */
    public String[][] rows() {
        String[] v = values();
        String[][] r = new String[v.length][];
        for (int i = 0; i < v.length; i++) r[i] = new String[] {NAMES[i], isBlank(v[i]) ? "—" : v[i]};
        return r;
    }

    private String[] values() { return new String[] {code, fullName, dateOfBirth, idNumber, phone, email, relation, apartment}; }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
}
