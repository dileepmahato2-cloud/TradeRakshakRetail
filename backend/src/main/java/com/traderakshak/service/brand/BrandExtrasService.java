package com.traderakshak.service.brand;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.InitialDirContext;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** Phase 7 white label: logos, domains, XML export and import. */
@Service
@RequiredArgsConstructor
public class BrandExtrasService {

    static final int MAX_LOGO = 200 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final BrandService brands;
    private final AuditLog audit;

    // ── Logos ───────────────────────────────────────────────────────────────

    /** PNG or JPEG under 200 KB, decoded and written again (drops metadata and anything hidden); SVG never. */
    @Transactional
    public Map<String, Object> upload(User u, long inst, String kind, byte[] file) {
        brands.requireEdit(u, inst);
        if (!Set.of("LOGO_LIGHT", "LOGO_DARK", "FAVICON").contains(kind)) throw new SupportException(400, "BRAND-030", "Unknown image kind.");
        Map<String, Object> img = reencode(file);
        Long id = jdbc.queryForObject("INSERT INTO brand_asset (institution_id, kind, mime, sha256, bytes, width, height, created_by) VALUES (?,?,?,?,?,?,?,?) RETURNING id", Long.class,
            inst, kind, img.get("mime"), img.get("sha256"), img.get("bytes"), img.get("width"), img.get("height"), u.getId());
        return Map.of("id", id, "width", img.get("width"), "height", img.get("height"));
    }

    static Map<String, Object> reencode(byte[] file) {
        if (file == null || file.length == 0) throw new SupportException(400, "BRAND-031", "Choose an image.");
        if (file.length > MAX_LOGO) throw new SupportException(400, "BRAND-032", "The image must be under 200 KB.");
        boolean png = file.length > 8 && (file[0] & 0xFF) == 0x89 && file[1] == 'P' && file[2] == 'N' && file[3] == 'G';
        boolean jpeg = file.length > 3 && (file[0] & 0xFF) == 0xFF && (file[1] & 0xFF) == 0xD8 && (file[2] & 0xFF) == 0xFF;
        if (!png && !jpeg) throw new SupportException(400, "BRAND-033", "Only PNG or JPEG images are accepted (SVG is not, because it can carry scripts).");
        try {
            BufferedImage in = ImageIO.read(new ByteArrayInputStream(file));
            if (in == null) throw new SupportException(400, "BRAND-034", "This image could not be read.");
            if (in.getWidth() > 2000 || in.getHeight() > 2000) throw new SupportException(400, "BRAND-035", "The image may be at most 2000 × 2000 pixels.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            String fmt = png ? "png" : "jpg";
            BufferedImage copy = new BufferedImage(in.getWidth(), in.getHeight(), png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            copy.getGraphics().drawImage(in, 0, 0, null);
            ImageIO.write(copy, fmt, out);
            byte[] bytes = out.toByteArray();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("mime", png ? "image/png" : "image/jpeg");
            m.put("bytes", bytes);
            m.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            m.put("width", in.getWidth());
            m.put("height", in.getHeight());
            return m;
        } catch (SupportException e) {
            throw e;
        } catch (Exception e) {
            throw new SupportException(400, "BRAND-034", "This image could not be read.");
        }
    }

    /** Public: logos are shown on the login page before anyone signs in. */
    public Map<String, Object> asset(long id) {
        return jdbc.queryForList("SELECT mime, bytes FROM brand_asset WHERE id = ?", id).stream().findFirst()
            .orElseThrow(() -> new SupportException(404, "BRAND-404", "No such image."));
    }

    // ── Domains ─────────────────────────────────────────────────────────────

    /** name.platform-domain, live at once. One sub-domain per institute; asking again replaces it. */
    @Transactional
    public void subdomain(User u, long inst, String name) {
        brands.requireEdit(u, inst);
        String base = brands.platformDomain();
        if (base.isEmpty()) throw new SupportException(409, "BRAND-040", "The platform domain is not set yet (Application Settings: white_label.platform_domain).");
        String n = BrandService.str(name).trim().toLowerCase(Locale.ROOT);
        if (!BrandService.SUB.matcher(n).matches()) throw new SupportException(400, "BRAND-041", "Use 3 to 30 letters, digits or hyphens, starting and ending with a letter or digit.");
        String bad = BrandService.reserved(n.replace('-', ' '));
        if (bad != null) throw new SupportException(400, "BRAND-042", "\"" + bad + "\" is reserved: it imitates the platform, a broker, an exchange or a regulator.");
        String host = n + "." + base;
        Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM brand_domain WHERE lower(host) = ? AND status <> 'REMOVED' AND institution_id <> ?", Integer.class, host, inst);
        if (taken != null && taken > 0) throw new SupportException(409, "BRAND-043", "That name is taken.");
        jdbc.update("UPDATE brand_domain SET status = 'REMOVED' WHERE institution_id = ? AND kind = 'SUBDOMAIN' AND status <> 'REMOVED'", inst);
        jdbc.update("INSERT INTO brand_domain (institution_id, host, kind, status, requested_by, verified_at) VALUES (?,?, 'SUBDOMAIN', 'ACTIVE', ?, now())", inst, host, u.getId());
        audit.record(u, "BRAND_SUBDOMAIN", "institution", inst, host, inst, Map.of("host", host));
    }

    /** A custom domain waits for DNS proof: a CNAME to the platform and a TXT record holding a one-time token. */
    @Transactional
    public void requestCustom(User u, long inst, String hostIn) {
        brands.requireEdit(u, inst);
        String host = BrandService.str(hostIn).trim().toLowerCase(Locale.ROOT).replaceAll("^https?://", "").replaceAll("/.*$", "");
        if (!host.matches("^(?=.{4,190}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,}$")) throw new SupportException(400, "BRAND-044", "Write a domain such as learn.example.com.");
        String base = brands.platformDomain();
        if (base.isEmpty()) throw new SupportException(409, "BRAND-040", "The platform domain is not set yet (Application Settings: white_label.platform_domain).");
        if (host.endsWith("." + base) || host.equals(base)) throw new SupportException(400, "BRAND-045", "Use the sub-domain form for names under " + base + ".");
        String bad = BrandService.reserved(host.replace('.', ' ').replace('-', ' '));
        if (bad != null) throw new SupportException(400, "BRAND-042", "\"" + bad + "\" is reserved: it imitates the platform, a broker, an exchange or a regulator.");
        Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM brand_domain WHERE lower(host) = ? AND status <> 'REMOVED'", Integer.class, host);
        if (taken != null && taken > 0) throw new SupportException(409, "BRAND-043", "That domain is already registered here.");
        byte[] t = new byte[16];
        RANDOM.nextBytes(t);
        jdbc.update("INSERT INTO brand_domain (institution_id, host, kind, status, txt_token, cname_target, requested_by) VALUES (?,?, 'CUSTOM', 'PENDING', ?, ?, ?)",
            inst, host, "traderakshak-verify=" + HexFormat.of().formatHex(t), "brands." + base, u.getId());
        audit.record(u, "BRAND_DOMAIN_REQUEST", "institution", inst, host, inst, Map.of("host", host));
    }

    /** Check DNS. Only the Super Admin turns a custom domain on; a verified one whose CNAME moved away is marked dangling. */
    @Transactional
    public Map<String, Object> check(User u, long inst, long domainId) {
        brands.requireEdit(u, inst);
        Map<String, Object> d = jdbc.queryForList("SELECT * FROM brand_domain WHERE id = ? AND institution_id = ? AND kind = 'CUSTOM' AND status <> 'REMOVED'", domainId, inst)
            .stream().findFirst().orElseThrow(() -> new SupportException(404, "BRAND-404", "No such domain."));
        String host = BrandService.str(d.get("host"));
        List<String> cname = dns(host, "CNAME"), txt = dns("_traderakshak." + host, "TXT");
        boolean cnameOk = cname.stream().anyMatch(c -> c.replaceAll("\\.$", "").equalsIgnoreCase(BrandService.str(d.get("cname_target"))));
        boolean txtOk = txt.stream().anyMatch(t -> t.replace("\"", "").trim().equals(BrandService.str(d.get("txt_token"))));
        String was = BrandService.str(d.get("status"));
        String result = "CNAME " + (cnameOk ? "found" : "not found (" + (cname.isEmpty() ? "none" : String.join(", ", cname)) + ")") + "; TXT " + (txtOk ? "found" : "not found");
        String status;
        if (cnameOk && txtOk) status = brands.superAdmin(u) || "VERIFIED".equals(was) ? "VERIFIED" : "PENDING";
        else status = "VERIFIED".equals(was) ? "DANGLING" : "FAILED";
        if (cnameOk && txtOk && "PENDING".equals(status)) result += "; waiting for the Super Admin to switch it on";
        jdbc.update("UPDATE brand_domain SET status = ?, last_result = ?, last_checked_at = now(), verified_at = CASE WHEN ? = 'VERIFIED' AND verified_at IS NULL THEN now() ELSE verified_at END WHERE id = ?",
            status, result, status, domainId);
        audit.record(u, "BRAND_DOMAIN_CHECK", "institution", inst, host, inst, Map.of("status", status, "result", result));
        return Map.of("status", status, "result", result);
    }

    @Transactional
    public void removeDomain(User u, long inst, long domainId) {
        brands.requireEdit(u, inst);
        if (jdbc.update("UPDATE brand_domain SET status = 'REMOVED' WHERE id = ? AND institution_id = ?", domainId, inst) == 0)
            throw new SupportException(404, "BRAND-404", "No such domain.");
    }

    /** Looked up through the JDK's own DNS client: no library. An unknown name is an empty list. */
    static List<String> dns(String name, String type) {
        try {
            Hashtable<String, String> env = new Hashtable<>();
            env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            env.put("com.sun.jndi.dns.timeout.initial", "2000");
            env.put("com.sun.jndi.dns.timeout.retries", "1");
            Attributes attrs = new InitialDirContext(env).getAttributes(name, new String[]{type});
            Attribute a = attrs.get(type);
            List<String> out = new ArrayList<>();
            if (a != null) for (int i = 0; i < a.size(); i++) out.add(String.valueOf(a.get(i)));
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    // ── XML export and import ───────────────────────────────────────────────

    /** The draft as XML, images included (base64), so another institute (a franchise) can import it. */
    public String exportXml(User u, long inst) {
        Map<String, Object> ed = brands.editor(u, inst);
        @SuppressWarnings("unchecked") Map<String, Object> p = (Map<String, Object>) ed.get("draft");
        try {
            Document doc = builder().newDocument();
            Element root = doc.createElement("brand");
            root.setAttribute("format", "traderakshak-brand-1");
            doc.appendChild(root);
            for (Map.Entry<String, Object> e : p.entrySet()) {
                if (Set.of("logoLight", "logoDark", "favicon").contains(e.getKey())) {
                    if (e.getValue() instanceof Number n) {
                        Map<String, Object> a = asset(n.longValue());
                        Element img = doc.createElement(e.getKey());
                        img.setAttribute("mime", BrandService.str(a.get("mime")));
                        img.setTextContent(Base64.getEncoder().encodeToString((byte[]) a.get("bytes")));
                        root.appendChild(img);
                    }
                    continue;
                }
                if (e.getKey().equals("hidePoweredBy")) continue;   // a paid option: not carried between institutes
                Element el = doc.createElement(e.getKey());
                if (e.getValue() instanceof Collection<?> c) for (Object o : c) { Element i = doc.createElement("route"); i.setTextContent(String.valueOf(o)); el.appendChild(i); }
                else el.setTextContent(e.getValue() == null ? "" : String.valueOf(e.getValue()));
                root.appendChild(el);
            }
            Transformer t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.INDENT, "yes");
            StringWriter w = new StringWriter();
            t.transform(new DOMSource(doc), new StreamResult(w));
            return w.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Brand export failed", e);
        }
    }

    /** Becomes the draft after the same checks as typing it in. Nothing is published by an import. */
    @Transactional
    public Map<String, Object> importXml(User u, long inst, byte[] xml) {
        brands.requireEdit(u, inst);
        if (xml == null || xml.length == 0 || xml.length > 1_000_000) throw new SupportException(400, "BRAND-050", "Choose a brand XML file of up to 1 MB.");
        Map<String, Object> in = new LinkedHashMap<>();
        try {
            Document doc = builder().parse(new ByteArrayInputStream(xml));
            Element root = doc.getDocumentElement();
            if (!"brand".equals(root.getTagName())) throw new SupportException(400, "BRAND-051", "This is not a brand file.");
            NodeList kids = root.getChildNodes();
            for (int i = 0; i < kids.getLength(); i++) {
                if (kids.item(i).getNodeType() != Node.ELEMENT_NODE) continue;
                Element el = (Element) kids.item(i);
                String k = el.getTagName();
                if (k.equals("hiddenMenu")) {
                    List<String> routes = new ArrayList<>();
                    NodeList r = el.getElementsByTagName("route");
                    for (int j = 0; j < r.getLength(); j++) routes.add(r.item(j).getTextContent());
                    in.put(k, routes);
                } else if (Set.of("logoLight", "logoDark", "favicon").contains(k)) {
                    byte[] bytes = Base64.getMimeDecoder().decode(el.getTextContent().trim());
                    in.put(k, ((Number) upload(u, inst, k.equals("favicon") ? "FAVICON" : k.equals("logoDark") ? "LOGO_DARK" : "LOGO_LIGHT", bytes).get("id")).longValue());
                } else in.put(k, el.getTextContent());
            }
        } catch (SupportException e) {
            throw e;
        } catch (Exception e) {
            throw new SupportException(400, "BRAND-052", "The brand file could not be read.");
        }
        Map<String, Object> out = brands.saveDraft(u, inst, in);
        audit.record(u, "BRAND_IMPORT", "institution", inst, "draft", inst, Map.of());
        return out;
    }

    /** No DTDs or external entities: an XML file cannot read the server's files or call out. */
    static DocumentBuilder builder() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f.newDocumentBuilder();
    }
}
