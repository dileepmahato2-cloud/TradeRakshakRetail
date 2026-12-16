package com.traderakshak.service.learning;

import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A one-page A4 landscape certificate as a PDF, with a QR code that opens the public check page.
 *
 * <p>Written by hand: a PDF of text and filled squares needs no PDF library. The QR modules come from ZXing core
 * (com.google.zxing:core), which is also what the test uses to decode the code back, proving it scans.
 * Text uses the PDF standard Helvetica fonts, which cover Western European letters; any other character
 * (for example Devanagari) is printed as "?" and the name still shows correctly on the check page.</p>
 */
public final class CertificatePdf {

    private static final Charset WIN = Charset.forName("windows-1252");
    static final float W = 842, H = 595;   // A4 landscape, points

    private CertificatePdf() {}

    /** The QR modules for a text: true is dark. */
    static boolean[][] qr(String text) {
        try {
            ByteMatrix m = Encoder.encode(text, ErrorCorrectionLevel.M, Map.of(EncodeHintType.CHARACTER_SET, "UTF-8")).getMatrix();
            boolean[][] out = new boolean[m.getHeight()][m.getWidth()];
            for (int y = 0; y < m.getHeight(); y++) for (int x = 0; x < m.getWidth(); x++) out[y][x] = m.get(x, y) == 1;
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("The QR code could not be made: " + e.getMessage(), e);
        }
    }

    /**
     * @param f learner, title, institute, issued_at, final_score (may be null), certificate_number
     */
    public static byte[] render(Map<String, Object> f, String verifyUrl) {
        StringBuilder c = new StringBuilder();
        // Frame
        c.append("0.15 0.39 0.92 RG 3 w 24 24 ").append(W - 48).append(' ').append(H - 48).append(" re S\n");
        c.append("0.80 0.84 0.90 RG 0.8 w 34 34 ").append(W - 68).append(' ').append(H - 68).append(" re S\n");
        String institute = str(f.get("institute"));
        centre(c, "F2", 15, 520, institute.isBlank() ? "TradeRakshak" : institute, "0.15 0.39 0.92");
        centre(c, "F2", 34, 460, "Certificate of Completion", "0.07 0.09 0.15");
        centre(c, "F1", 14, 418, "This is to certify that", "0.30 0.35 0.45");
        centre(c, "F2", 28, 378, str(f.get("learner")), "0.07 0.09 0.15");
        centre(c, "F1", 14, 340, "has successfully completed the course", "0.30 0.35 0.45");
        centre(c, "F2", 20, 306, str(f.get("title")), "0.07 0.09 0.15");
        String score = f.get("final_score") instanceof Number n ? String.format(java.util.Locale.ROOT, "Score %.0f%%  ·  ", n.doubleValue()) : "";
        centre(c, "F1", 12, 268, score + "Issued " + date(f.get("issued_at")), "0.30 0.35 0.45");
        text(c, "F1", 10, 60, 92, "Certificate number", "0.40 0.45 0.55");
        text(c, "F2", 13, 60, 74, str(f.get("certificate_number")), "0.07 0.09 0.15");
        text(c, "F1", 9, 60, 56, "Check it: scan the code, or open", "0.40 0.45 0.55");
        text(c, "F1", 9, 60, 44, verifyUrl, "0.15 0.39 0.92");
        text(c, "F1", 8, 60, 30, "For education. TradeRakshak is not a SEBI-registered investment adviser.", "0.50 0.55 0.62");
        // QR, bottom right, with its quiet zone kept white.
        boolean[][] q = qr(verifyUrl);
        float size = 104, cell = size / q.length, x0 = W - 60 - size, y0 = 44;
        c.append("1 1 1 rg ").append(x0 - 4 * cell).append(' ').append(y0 - 4 * cell).append(' ').append(size + 8 * cell).append(' ').append(size + 8 * cell).append(" re f\n");
        c.append("0 0 0 rg\n");
        for (int y = 0; y < q.length; y++)
            for (int x = 0; x < q[y].length; x++)
                if (q[y][x]) c.append(fmt(x0 + x * cell)).append(' ').append(fmt(y0 + (q.length - 1 - y) * cell)).append(' ')
                    .append(fmt(cell + 0.02f)).append(' ').append(fmt(cell + 0.02f)).append(" re\n");
        c.append("f\n");
        return pdf(c.toString().getBytes(WIN));
    }

    // ── Text ───────────────────────────────────────────────────────────────────

    private static void text(StringBuilder c, String font, float size, float x, float y, String s, String rgb) {
        c.append("BT ").append(rgb).append(" rg /").append(font).append(' ').append(size).append(" Tf ")
            .append(fmt(x)).append(' ').append(fmt(y)).append(" Td (").append(escape(s)).append(") Tj ET\n");
    }

    private static void centre(StringBuilder c, String font, float size, float y, String s, String rgb) {
        String t = fit(font, size, s, W - 120);
        text(c, font, size, (W - width(font, size, t)) / 2, y, t, rgb);
    }

    /** Shortens a line that would run past the frame. */
    static String fit(String font, float size, String s, float max) {
        String t = safe(s);
        if (width(font, size, t) <= max) return t;
        while (t.length() > 1 && width(font, size, t + "...") > max) t = t.substring(0, t.length() - 1);
        return t + "...";
    }

    /** Helvetica widths, approximate per character class, enough to centre a line. */
    static float width(String font, float size, String s) {
        float w = 0;
        boolean bold = "F2".equals(font);
        for (char ch : s.toCharArray()) {
            float u;
            if (ch == ' ') u = 278;
            else if ("iljI.,:;'!|".indexOf(ch) >= 0) u = 260;
            else if ("frt()-".indexOf(ch) >= 0) u = 333;
            else if ("mwMW".indexOf(ch) >= 0) u = 860;
            else if (Character.isUpperCase(ch)) u = 690;
            else if (Character.isDigit(ch)) u = 556;
            else u = 540;
            w += bold ? u * 1.06f : u;
        }
        return w * size / 1000f;
    }

    /** Only what the standard fonts can print: anything else becomes "?". */
    static String safe(String s) {
        CharsetEncoder enc = WIN.newEncoder();
        StringBuilder b = new StringBuilder();
        for (char ch : (s == null ? "" : s).toCharArray()) b.append(ch >= 32 && enc.canEncode(ch) ? ch : '?');
        return b.toString();
    }

    static String escape(String s) { return safe(s).replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)"); }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    private static String date(Object o) {
        String s = str(o);
        try { return java.time.LocalDate.parse(s.length() >= 10 ? s.substring(0, 10) : s).format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH)); }
        catch (Exception e) { return s; }
    }

    private static String fmt(float v) { return String.format(java.util.Locale.ROOT, "%.2f", v); }

    // ── File ───────────────────────────────────────────────────────────────────

    /** Catalog, pages, one page, the content stream and two standard fonts, with a correct cross-reference table. */
    static byte[] pdf(byte[] content) {
        List<byte[]> objects = new ArrayList<>();
        objects.add(ascii("<< /Type /Catalog /Pages 2 0 R >>"));
        objects.add(ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"));
        objects.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + (int) W + " " + (int) H + "] "
            + "/Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R >>"));
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.writeBytes(ascii("<< /Length " + content.length + " >>\nstream\n"));
        stream.writeBytes(content);
        stream.writeBytes(ascii("\nendstream"));
        objects.add(stream.toByteArray());
        objects.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"));
        objects.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>"));
        objects.add(ascii("<< /Title (Certificate) /Producer (TradeRakshak) >>"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("%PDF-1.4\n%âãÏÓ\n"));
        long[] offsets = new long[objects.size()];
        for (int i = 0; i < objects.size(); i++) {
            offsets[i] = out.size();
            out.writeBytes(ascii((i + 1) + " 0 obj\n"));
            out.writeBytes(objects.get(i));
            out.writeBytes(ascii("\nendobj\n"));
        }
        long xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objects.size() + 1) + "\n0000000000 65535 f \n");
        for (long o : offsets) x.append(String.format("%010d 00000 n \n", o));
        x.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R /Info ").append(objects.size()).append(" 0 R >>\nstartxref\n")
            .append(xref).append("\n%%EOF\n");
        out.writeBytes(ascii(x.toString()));
        return out.toByteArray();
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }
}
