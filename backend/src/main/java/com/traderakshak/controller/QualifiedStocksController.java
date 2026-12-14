package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.QualifiedStocksService;
import com.traderakshak.service.QualifiedStocksService.Query;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

/** Qualified Stocks: the 3:15 PM lists, day by day. What a login may see is decided in the service. */
@RestController @RequestMapping("/qualified-stocks") @RequiredArgsConstructor
public class QualifiedStocksController {

    private final QualifiedStocksService service;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> rows(@AuthenticationPrincipal User reader, Query q,
                                                                 @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok(ApiResponse.ok(service.page(reader, q, page)));
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<Map<String, Object>>> summary(@AuthenticationPrincipal User reader, Query q) {
        return ResponseEntity.ok(ApiResponse.ok(service.summary(reader, q)));
    }

    @GetMapping("/export")
    public void export(@AuthenticationPrincipal User reader, Query q, @RequestParam(defaultValue = "xlsx") String format,
                       HttpServletResponse response) throws IOException {
        QualifiedStocksService.Export x = service.export(reader, q, format);
        try {
            response.setContentType(x.type());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(x.name()).build().toString());
            response.setContentLengthLong(Files.size(x.file()));
            Files.copy(x.file(), response.getOutputStream());
            response.flushBuffer();
        } finally {
            QualifiedStocksService.delete(x.file());
        }
    }

    public record ListSetting(String publicName, boolean visible) {}

    @PutMapping("/lists/{id}")
    public ResponseEntity<ApiResponse<Void>> setList(@AuthenticationPrincipal User actor, @PathVariable long id, @RequestBody ListSetting s) {
        service.setList(actor, id, s.publicName(), s.visible());
        return ResponseEntity.ok(ApiResponse.ok("Saved.", null));
    }
}
