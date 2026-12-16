package com.traderakshak.service.brand;

import com.traderakshak.service.support.SupportException;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7 white-label rules: contrast guard, reserved names, image re-encoding, safe XML. */
class BrandRulesTest {

    @Test
    void contrastGuardPicksAReadableInkOrRefuses() {
        assertEquals("#FFFFFF", Contrast.ink("#2563EB").get("ink"));
        assertEquals(true, Contrast.ink("#2563EB").get("passes"));
        assertEquals("#0F172A", Contrast.ink("#FFD700").get("ink"));
        Map<String, Object> mid = Contrast.ink("#777777");
        assertEquals(false, mid.get("passes"), "neither white nor dark text reaches 4.5:1 on mid grey");
        assertEquals(21.0, Math.round(Contrast.ratio("#000000", "#FFFFFF") * 10) / 10.0);
    }

    @Test
    void marketColoursCannotBeImitated() {
        assertTrue(Contrast.tooCloseToMarket("#DC2626"));
        assertTrue(Contrast.tooCloseToMarket("#15B9A7"));
        assertFalse(Contrast.tooCloseToMarket("#2563EB"));
    }

    @Test
    void reservedNamesAreRefusedButOrdinaryWordsPass() {
        assertEquals("nse", BrandService.reserved("NSE Academy"));
        assertEquals("zerodha", BrandService.reserved("Zero-dha Learning"));
        assertEquals("traderakshak", BrandService.reserved("Trade Rakshak Pro"));
        assertEquals("sebi", BrandService.reserved("SEBI Certified Classes"));
        assertNull(BrandService.reserved("License Pro Academy"), "\"nse\" inside a word is not the exchange");
        assertNull(BrandService.reserved("Dalal Street Academy"));
    }

    @Test
    void imagesAreReencodedAndSvgIsRefused() throws Exception {
        BufferedImage img = new BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        Map<String, Object> r = BrandExtrasService.reencode(out.toByteArray());
        assertEquals("image/png", r.get("mime"));
        assertEquals(40, r.get("width"));
        assertNotNull(ImageIO.read(new ByteArrayInputStream((byte[]) r.get("bytes"))));
        byte[] svg = "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8);
        assertEquals(400, assertThrows(SupportException.class, () -> BrandExtrasService.reencode(svg)).getStatus());
        assertThrows(SupportException.class, () -> BrandExtrasService.reencode(new byte[BrandExtrasService.MAX_LOGO + 1]));
    }

    @Test
    void xmlWithADoctypeIsNotParsed() throws Exception {
        String evil = "<?xml version='1.0'?><!DOCTYPE b [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><brand><displayName>&x;</displayName></brand>";
        assertThrows(Exception.class, () -> BrandExtrasService.builder().parse(new ByteArrayInputStream(evil.getBytes(StandardCharsets.UTF_8))));
    }
}
