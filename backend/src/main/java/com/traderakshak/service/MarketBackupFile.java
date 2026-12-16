package com.traderakshak.service;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The market-data backup file: "TRB1", a 16-byte IV, gzip CSV encrypted with AES-256-CTR, then an HMAC-SHA-256
 * tag over everything before it (encrypt-then-MAC). CTR streams both ways, so a backup of millions of rows
 * never sits in memory; GCM in the JDK buffers the whole plain text when decrypting, which is why it is not used.
 *
 * <p>The CSV quotes every value and writes NULL as an empty unquoted field, so NULL and "" stay different.
 * The first record is the column names.
 */
public final class MarketBackupFile {

    static final byte[] MAGIC = "TRB1".getBytes(StandardCharsets.US_ASCII);
    static final int IV = 16, TAG = 32;

    private final byte[] encKey, macKey;

    /** Two keys derived from the installation's credential key, so the backup key is never the broker-secret key itself. */
    public MarketBackupFile(byte[] masterKey) {
        this.encKey = derive(masterKey, "market-backup-enc");
        this.macKey = derive(masterKey, "market-backup-mac");
    }

    private static byte[] derive(byte[] master, String label) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(master, "HmacSHA256"));
            return m.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    // ── Writing ───────────────────────────────────────────────────────────────

    /** Rows go in through {@link #row}; {@link #close} seals the file and returns its SHA-256. */
    public final class Writer implements Closeable {
        private final OutputStream file;
        private final MessageDigest sha;
        private final Mac mac;
        private final java.io.Writer out;
        private long rows;
        private String sha256;
        private boolean closed;

        Writer(Path path) throws Exception {
            file = new BufferedOutputStream(Files.newOutputStream(path), 1 << 16);
            sha = MessageDigest.getInstance("SHA-256");
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
            byte[] iv = new byte[IV];
            new SecureRandom().nextBytes(iv);
            raw(MAGIC); raw(iv);
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
            OutputStream tee = new FilterOutputStream(file) {
                @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
                @Override public void write(byte[] b, int off, int len) throws IOException { sha.update(b, off, len); mac.update(b, off, len); file.write(b, off, len); }
                @Override public void close() throws IOException { flush(); }   // the tag still has to go after
            };
            out = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(new CipherOutputStream(tee, c), 1 << 16), StandardCharsets.UTF_8), 1 << 16);
        }

        private void raw(byte[] b) throws IOException { sha.update(b); mac.update(b); file.write(b); }

        public void header(List<String> columns) throws IOException { record(columns); }

        public void row(List<String> values) throws IOException { record(values); rows++; }

        private void record(List<String> values) throws IOException {
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) out.write(',');
                String v = values.get(i);
                if (v == null) continue;
                out.write('"');
                out.write(v.replace("\"", "\"\""));
                out.write('"');
            }
            out.write('\n');
        }

        public long rows() { return rows; }

        public String sha256() { return sha256; }

        @Override public void close() throws IOException {
            if (closed) return;
            closed = true;
            out.close();                      // flushes gzip and the cipher into the tee
            byte[] tag = mac.doFinal();
            sha.update(tag);
            file.write(tag);
            file.close();
            sha256 = HexFormat.of().formatHex(sha.digest());
        }
    }

    public Writer write(Path path) throws Exception { return new Writer(path); }

    // ── Reading ───────────────────────────────────────────────────────────────

    /** The file's SHA-256, and whether its tag proves it was written with this key and not changed since. */
    public record Check(String sha256, boolean authentic, long bytes) {}

    public Check check(Path path) throws Exception {
        long size = Files.size(path);
        if (size < MAGIC.length + IV + TAG) return new Check(null, false, size);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        byte[] tag = new byte[TAG];
        try (InputStream in = new BufferedInputStream(Files.newInputStream(path), 1 << 16)) {
            long body = size - TAG;
            byte[] buf = new byte[1 << 16];
            long left = body;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new EOFException();
                sha.update(buf, 0, n); mac.update(buf, 0, n); left -= n;
            }
            if (in.readNBytes(tag, 0, TAG) != TAG) throw new EOFException();
        }
        sha.update(tag);
        boolean head;
        try (InputStream in = Files.newInputStream(path)) { head = Arrays.equals(in.readNBytes(MAGIC.length), MAGIC); }
        return new Check(HexFormat.of().formatHex(sha.digest()), head && MessageDigest.isEqual(tag, mac.doFinal()), size);
    }

    public interface RowSink { void accept(List<String> columns, List<String> values) throws Exception; }

    /** Streams every row to the sink and returns how many. Call {@link #check} first: this does not authenticate. */
    public long read(Path path, RowSink sink) throws Exception {
        long size = Files.size(path);
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(path), 1 << 16)) {
            byte[] head = raw.readNBytes(MAGIC.length);
            if (!Arrays.equals(head, MAGIC)) throw new IOException("Not a TradeRakshak market backup.");
            byte[] iv = raw.readNBytes(IV);
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encKey, "AES"), new IvParameterSpec(iv));
            InputStream body = new LimitedStream(raw, size - MAGIC.length - IV - TAG);
            try (Reader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(new CipherInputStream(body, c), 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
                List<String> columns = next(r);
                if (columns == null) return 0;
                long n = 0;
                for (List<String> v; (v = next(r)) != null; n++) sink.accept(columns, v);
                return n;
            }
        }
    }

    /** One CSV record, or null at the end. Quoted values may hold commas, quotes and new lines. */
    static List<String> next(Reader r) throws IOException {
        int ch = r.read();
        if (ch < 0) return null;
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean quoted = false, inQuotes = false;
        while (true) {
            if (inQuotes) {
                if (ch < 0) throw new EOFException("The backup ends inside a value.");
                if (ch == '"') {
                    int nx = r.read();
                    if (nx == '"') b.append('"');
                    else { inQuotes = false; ch = nx; continue; }
                } else b.append((char) ch);
            } else if (ch == '"') { inQuotes = true; quoted = true; }
            else if (ch == ',' || ch == '\n' || ch < 0) {
                out.add(quoted ? b.toString() : null);
                b.setLength(0); quoted = false;
                if (ch != ',') return out;
            } else b.append((char) ch);
            ch = r.read();
        }
    }

    private static final class LimitedStream extends FilterInputStream {
        private long left;
        LimitedStream(InputStream in, long limit) { super(in); left = limit; }
        @Override public int read() throws IOException { if (left <= 0) return -1; int b = super.read(); if (b >= 0) left--; return b; }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = super.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }
        @Override public void close() {}   // the outer stream closes the file
    }
}
