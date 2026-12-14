package com.traderakshak.security;

// =============================================================================
// JWT token generation and validation (replaces Python itsdangerous sessions)
// BRD §17 L2 — 30-minute token expiry, RS256-compatible via HS512
// =============================================================================

import com.traderakshak.config.AppProperties;
import com.traderakshak.entity.User;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtService {

    private final AppProperties props;

    /** Claim marking a token as a refresh token rather than an access token. */
    public static final String TOKEN_TYPE_CLAIM = "typ";
    public static final String REFRESH_TOKEN_TYPE = "refresh";

    private final LocalKeys keys;

    public JwtService(AppProperties props, LocalKeys keys) {
        this.props = props;
        this.keys = keys;
    }

    // ── Token generation ──────────────────────────────────────────────────────

    /** The account's version and the sign-in this token belongs to; see {@link SessionService}. */
    private static final String VERSION_CLAIM = "v", SESSION_CLAIM = "sid";

    public String generateToken(User user, Long session) {
        return buildToken(claims(user, session), user, props.getJwt().getExpirationMs());
    }

    public String generateRefreshToken(User user, Long session) {
        Map<String, Object> claims = claims(user, session);
        claims.put(TOKEN_TYPE_CLAIM, REFRESH_TOKEN_TYPE);
        return buildToken(claims, user, props.getJwt().getRefreshExpirationMs());
    }

    /** Lets a browser load the script files of the administrator screens, and nothing else: it opens no address. */
    private static final String SCREENS_TOKEN_TYPE = "screens";

    public String screensPass() {
        return Jwts.builder().claims(Map.of(TOKEN_TYPE_CLAIM, SCREENS_TOKEN_TYPE)).subject(SCREENS_TOKEN_TYPE)
            .expiration(new Date(System.currentTimeMillis() + props.getJwt().getRefreshExpirationMs())).signWith(getSigningKey(), Jwts.SIG.HS512).compact();
    }

    public boolean isScreensPass(String token) {
        try { return SCREENS_TOKEN_TYPE.equals(extractAllClaims(token).get(TOKEN_TYPE_CLAIM, String.class)); }
        catch (Exception e) { return false; }
    }

    private static Map<String, Object> claims(User user, Long session) {
        Map<String, Object> claims = new HashMap<>();
        claims.put(VERSION_CLAIM, version(user));
        if (session != null) claims.put(SESSION_CLAIM, session);
        return claims;
    }

    private static int version(UserDetails u) { return u instanceof User x && x.getTokenVersion() != null ? x.getTokenVersion() : 0; }

    /**
     * The sign-in this token belongs to, or null for one made before sign-ins were numbered. Also
     * answered for a token whose time is over, so signing out after half an hour still ends the session.
     */
    public Long sessionOf(String token) {
        Claims c;
        try { c = extractAllClaims(token); }
        catch (io.jsonwebtoken.ExpiredJwtException e) { c = e.getClaims(); }
        return c.get(SESSION_CLAIM) instanceof Number n ? n.longValue() : null;
    }

    /**
     * True only for tokens minted by {@link #generateRefreshToken}. Access and
     * refresh tokens are otherwise identical apart from their expiry, so without this marker
     * a stolen 30-minute access token could be replayed against /auth/refresh to mint new
     * ones indefinitely — which would defeat the short access-token lifetime entirely.
     */
    public boolean isRefreshToken(String token) {
        try {
            return REFRESH_TOKEN_TYPE.equals(extractClaim(token, c -> c.get(TOKEN_TYPE_CLAIM, String.class)));
        } catch (Exception e) {
            return false;
        }
    }

    private String buildToken(Map<String, Object> extraClaims,
                               UserDetails userDetails,
                               long expirationMs) {
        return Jwts.builder()
            .claims(extraClaims)
            .subject(userDetails.getUsername())
            .issuedAt(new Date())
            .expiration(new Date(System.currentTimeMillis() + expirationMs))
            .signWith(getSigningKey(), Jwts.SIG.HS512)
            .compact();
    }

    // ── Token validation ──────────────────────────────────────────────────────

    public boolean isTokenValid(String token, UserDetails userDetails) {
        final String username = extractUsername(token);
        int made = extractClaim(token, c -> c.get(VERSION_CLAIM) instanceof Number n ? n.intValue() : 0);
        return username.equals(userDetails.getUsername()) && !isTokenExpired(token) && made == version(userDetails);
    }

    /**
     * May this token open the app? A refresh token may not: it lives 24 hours and is only good for
     * getting a new access token. Nor may a login that has been switched off since it was issued.
     */
    public boolean isAccessToken(String token, UserDetails userDetails) {
        return isTokenValid(token, userDetails) && !isRefreshToken(token) && userDetails.isEnabled();
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public Date extractExpiration(String token) {
        return extractClaim(token, Claims::getExpiration);
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    private boolean isTokenExpired(String token) {
        return extractExpiration(token).before(new Date());
    }

    private Claims extractAllClaims(String token) {
        return Jwts.parser()
            .verifyWith(getSigningKey())
            .build()
            .parseSignedClaims(token)
            .getPayload();
    }

    private SecretKey getSigningKey() {
        try {
            byte[] keyBytes = java.security.MessageDigest.getInstance("SHA-512")
                .digest(keys.jwtSecret()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Keys.hmacShaKeyFor(keyBytes);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is not available", e);
        }
    }
}
