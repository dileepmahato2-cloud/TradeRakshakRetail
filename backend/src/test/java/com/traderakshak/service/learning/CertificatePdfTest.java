package com.traderakshak.service.learning;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class CertificatePdfTest {

    private static final String URL = "https://app.example.in/verify/0123456789abcdef01234567";

    @Test
    void theQrCodeScansBackToTheCheckPage() throws Exception {
        boolean[][] q = CertificatePdf.qr(URL);
        int scale = 6, quiet = 4, n = q.length, side = (n + 2 * quiet) * scale;
        int[] px = new int[side * side];
        for (int y = 0; y < side; y++)
            for (int x = 0; x < side; x++) {
                int mx = x / scale - quiet, my = y / scale - quiet;
                boolean dark = mx >= 0 && my >= 0 && mx < n && my < n && q[my][mx];
                px[y * side + x] = dark ? 0xFF000000 : 0xFFFFFFFF;
            }
        var read = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(side, side, px))));
        assertEquals(URL, read.getText());
    }

    @Test
    void thePdfIsWellFormedWithCorrectOffsets() {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("learner", "Asha (A.) Verma \\ test");
        f.put("title", "Price action basics");
        f.put("institute", "Demo Academy");
        f.put("issued_at", "2026-12-16 10:30:00");
        f.put("final_score", 87.5);
        f.put("certificate_number", "TR-CERT-2026-ABCD1234");
        byte[] pdf = CertificatePdf.render(f, URL);
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        assertTrue(s.startsWith("%PDF-1.4"));
        assertTrue(s.endsWith("%%EOF\n"));
        Matcher sx = Pattern.compile("startxref\n(\\d+)\n").matcher(s);
        assertTrue(sx.find());
        int xref = Integer.parseInt(sx.group(1));
        assertTrue(s.startsWith("xref", xref));
        Matcher e = Pattern.compile("(\\d{10}) 00000 n ").matcher(s.substring(xref));
        int obj = 1;
        while (e.find()) assertTrue(s.startsWith(obj++ + " 0 obj", Integer.parseInt(e.group(1))), "object " + (obj - 1));
        assertEquals(8, obj, "seven objects");
        Matcher len = Pattern.compile("/Length (\\d+) >>\nstream\n").matcher(s);
        assertTrue(len.find());
        assertTrue(s.startsWith("\nendstream", len.end() + Integer.parseInt(len.group(1))), "stream length is exact");
        assertTrue(s.contains("(Asha \\(A.\\) Verma \\\\ test) Tj"), "brackets and backslashes are escaped");
        assertTrue(s.contains("Score 88%"));
        assertTrue(s.contains("16 December 2026"));
    }

    @Test
    void lettersTheFontCannotPrintBecomeQuestionMarksAndLongLinesAreShortened() {
        assertEquals("?? Kumar", CertificatePdf.safe("\u0930\u093e Kumar"));
        assertEquals("José", CertificatePdf.safe("José"));
        String longTitle = "A".repeat(300);
        assertTrue(CertificatePdf.fit("F2", 20, longTitle, 700).endsWith("..."));
        assertTrue(CertificatePdf.width("F2", 20, CertificatePdf.fit("F2", 20, longTitle, 700)) <= 700);
    }
}
