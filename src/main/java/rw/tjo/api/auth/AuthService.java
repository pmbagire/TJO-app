package rw.tjo.api.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.tjo.api.security.JwtService;
import rw.tjo.api.web.ApiProblem;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class AuthService {
    private static final Pattern PASSWORD =
            Pattern.compile("^(?=.*[A-Z])(?=.*[^A-Za-z0-9]).{8,}$");
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final byte[] nidKey;
    private final String adminSetupCode;
    public AuthService(JdbcTemplate jdbc, PasswordEncoder passwordEncoder, JwtService jwtService,
                      @Value("${tjo.nid-hmac-key}") String nidKey,
                      @Value("${tjo.admin.setup-code:}") String adminSetupCode) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        if (nidKey == null || nidKey.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("TJO_NID_HMAC_KEY must contain at least 32 bytes.");
        }
        this.nidKey = nidKey.getBytes(StandardCharsets.UTF_8);
        this.adminSetupCode = adminSetupCode == null ? "" : adminSetupCode;
    }

    @Transactional
    public Map<String, Object> registerWorker(WorkerRegistration request) {
        requirePassword(request.password());
        if (!request.nid().matches("\\d{16}")) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_NID");
        }
        if (!request.phone().matches("07\\d{8}")) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PHONE");
        }
        String username = request.username().trim();
        if (exists("SELECT COUNT(*) FROM accounts WHERE username = ?", username)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_USERNAME");
        }
        String nidHash = hashNid(request.nid());
        if (exists("SELECT COUNT(*) FROM workers WHERE nid_hmac = ?", nidHash)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_NID");
        }
        long sectorId = sectorId(request.province(), request.district(), request.sector());
        long accountId = insertAccount("WORKER", username, null, request.password(),
                languageCode(request.preferredLanguage()));
        jdbc.update("INSERT INTO workers(account_id,nid_hmac,phone,gender_code,sector_id) "
                        + "VALUES(?,?,?,?,?)",
                accountId, nidHash, request.phone(), request.gender(), sectorId);
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json) "
                        + "VALUES(?,?,JSON_OBJECT())", accountId, "REGISTRATION_SUCCESS");
        audit(accountId, "WORKER", accountId, "WORKER_REGISTERED");
        return session(accountId, "WORKER");
    }

    @Transactional
    public Map<String, Object> registerCompany(CompanyRegistration request) {
        requirePassword(request.password());
        if (!org.springframework.util.StringUtils.hasText(request.email())
                || !request.email().contains("@")) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_EMAIL");
        }
        if (request.description().trim().split("\\s+").length > 100) {
            throw problem(HttpStatus.BAD_REQUEST, "DESCRIPTION_TOO_LONG");
        }
        String email = request.email().trim().toLowerCase();
        if (exists("SELECT COUNT(*) FROM accounts WHERE email = ?", email)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_EMAIL");
        }
        long sectorId = sectorId(request.province(), request.district(), request.sector());
        long accountId = insertAccount("HR", null, email, request.password(), "en");
        jdbc.update("INSERT INTO companies(name,description,sector_id,verification_status) "
                        + "VALUES(?,?,?,'PENDING')",
                request.companyName().trim(), request.description().trim(), sectorId);
        long companyId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("INSERT INTO hr_accounts(account_id,company_id,display_name) VALUES(?,?,?)",
                accountId, companyId, email);
        audit(accountId, "COMPANY", companyId, "COMPANY_REGISTERED");
        return session(accountId, "HR");
    }

    @Transactional
    public Map<String, Object> registerAdmin(AdminRegistration request) {
        if (adminSetupCode.isBlank()
                || !MessageDigest.isEqual(adminSetupCode.getBytes(StandardCharsets.UTF_8),
                request.setupCode().getBytes(StandardCharsets.UTF_8))) {
            throw problem(HttpStatus.FORBIDDEN, "INVALID_ADMIN_SETUP_CODE");
        }
        requirePassword(request.password());
        String email = request.email().trim().toLowerCase();
        if (exists("SELECT COUNT(*) FROM accounts WHERE email=?", email)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_EMAIL");
        }
        Integer admins = jdbc.queryForObject("SELECT COUNT(*) FROM system_admin", Integer.class);
        if (admins != null && admins > 0) {
            throw problem(HttpStatus.CONFLICT, "ADMIN_ALREADY_EXISTS");
        }
        long accountId = insertAccount("ADMIN", request.displayName().trim(), email,
                request.password(), "en");
        try {
            jdbc.update("INSERT INTO system_admin(singleton_id,account_id) VALUES(1,?)",
                    accountId);
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            throw problem(HttpStatus.CONFLICT, "ADMIN_ALREADY_EXISTS");
        }
        audit(accountId, "ADMIN", accountId, "ADMIN_REGISTERED");
        return session(accountId, "ADMIN");
    }

    private void audit(long accountId, String entityType, long entityId, String action) {
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?,?,?,?)",
                accountId, entityType, entityId, action);
    }

    public Map<String, Object> loginWorker(String username, String password) {
        return login("WORKER", username, password);
    }

    public Map<String, Object> loginHr(String email, String password) {
        return login("HR", email == null ? null : email.toLowerCase(), password);
    }

    public Map<String, Object> loginAdmin(String email, String password) {
        return login("ADMIN", email == null ? null : email.toLowerCase(), password);
    }

    public Map<String, Object> loginByUsername(String username, String password) {
        if (!org.springframework.util.StringUtils.hasText(username)
                || !org.springframework.util.StringUtils.hasText(password)) {
            throw problem(HttpStatus.BAD_REQUEST, "MISSING_LOGIN");
        }
        var matches = jdbc.query(
                "SELECT a.id,a.role,a.password_hash FROM accounts a "
                        + "LEFT JOIN hr_accounts h ON h.account_id=a.id "
                        + "LEFT JOIN companies c ON c.id=h.company_id "
                        + "WHERE a.active=TRUE AND ("
                        + "(a.role IN ('WORKER','ADMIN') AND a.username=?) OR "
                        + "(a.role='ADMIN' AND LOWER(a.email)=LOWER(?)) OR "
                        + "(a.role='HR' AND (c.name=? OR LOWER(a.email)=LOWER(?))))",
                (rs, row) -> new LoginCandidate(rs.getLong("id"), rs.getString("role"),
                        rs.getString("password_hash")),
                username.trim(), username.trim(), username.trim(), username.trim());
        var validAccounts = matches.stream()
                .filter(account -> passwordEncoder.matches(password, account.passwordHash()))
                .toList();
        if (validAccounts.size() != 1) {
            throw problem(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        }
        LoginCandidate account = validAccounts.get(0);
        return session(account.accountId(), account.role());
    }

    private Map<String, Object> login(String role, String login, String password) {
        if (!org.springframework.util.StringUtils.hasText(login)
                || !org.springframework.util.StringUtils.hasText(password)) {
            throw problem(HttpStatus.BAD_REQUEST, "MISSING_LOGIN");
        }
        var matches = jdbc.query(
                "SELECT id,password_hash FROM accounts WHERE role=? AND active=TRUE AND "
                        + (role.equals("WORKER") ? "username=?" : "email=?"),
                (rs, row) -> Map.entry(rs.getLong("id"), rs.getString("password_hash")),
                role, login.trim());
        if (matches.size() != 1 || !passwordEncoder.matches(password, matches.get(0).getValue())) {
            throw problem(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        }
        return session(matches.get(0).getKey(), role);
    }

    private long insertAccount(String role, String username, String email,
                               String password, String language) {
        jdbc.update("INSERT INTO accounts(role,username,email,password_hash,preferred_language) "
                        + "VALUES(?,?,?,?,?)", role, username, email,
                passwordEncoder.encode(password), language);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private Map<String, Object> session(long accountId, String role) {
        return Map.of("accountId", accountId, "role", role, "token",
                jwtService.issue(accountId, role));
    }

    private long sectorId(String province, String district, String sector) {
        var ids = jdbc.query(
                "SELECT s.id FROM sectors s JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id "
                        + "WHERE p.name=? AND d.name=? AND s.name=?",
                (rs, row) -> rs.getLong(1), province, district, sector);
        if (ids.size() != 1) throw problem(HttpStatus.BAD_REQUEST, "INVALID_LOCATION");
        return ids.get(0);
    }

    private boolean exists(String sql, Object value) {
        Integer count = jdbc.queryForObject(sql, Integer.class, value);
        return count != null && count > 0;
    }

    private String hashNid(String nid) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(nidKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(nid.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not securely process the national ID.", exception);
        }
    }

    private void requirePassword(String password) {
        if (password == null || !PASSWORD.matcher(password).matches()) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD");
        }
    }

    private String languageCode(String language) {
        return "en".equals(language) ? "en" : "rw";
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }

    public record WorkerRegistration(String username, String nid, String phone, String gender,
                                     String province, String district, String sector,
                                     String password, String preferredLanguage) { }

    public record CompanyRegistration(String companyName, String email, String province,
                                      String district, String sector, String description,
                                      String password) { }
    public record AdminRegistration(String displayName, String email, String password,
                                    String setupCode) { }
    public record LoginCandidate(long accountId, String role, String passwordHash) { }
}
