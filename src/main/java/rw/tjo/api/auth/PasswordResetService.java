package rw.tjo.api.auth;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.tjo.api.web.ApiProblem;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class PasswordResetService {
    private static final Pattern PASSWORD =
            Pattern.compile("^(?=.*[A-Z])(?=.*[^A-Za-z0-9]).{8,}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String GENERIC_REQUEST_MESSAGE =
            "If the account details match, the request will be reviewed by an administrator.";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public PasswordResetService(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public Map<String, Object> request(String role, String identifier, String phone) {
        String normalizedRole = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (!List.of("WORKER", "HR").contains(normalizedRole)
                || identifier == null || identifier.isBlank()
                || identifier.length() > 254
                || ("WORKER".equals(normalizedRole)
                && (phone == null || !phone.matches("07\\d{8}")))) {
            return Map.of("message", GENERIC_REQUEST_MESSAGE);
        }

        Long accountId = findAccount(normalizedRole, identifier.trim(), phone);
        if (accountId != null) {
            jdbc.queryForObject("SELECT id FROM accounts WHERE id=? FOR UPDATE",
                    Long.class, accountId);
            Long recent = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM password_reset_requests WHERE account_id=? "
                            + "AND created_at>=CURRENT_TIMESTAMP-INTERVAL 1 DAY",
                    Long.class, accountId);
            if (recent == null || recent == 0) {
                jdbc.update("INSERT INTO password_reset_requests(account_id) VALUES(?)",
                        accountId);
                jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                                + "VALUES(?, 'ACCOUNT', ?, 'PASSWORD_RESET_REQUESTED')",
                        accountId, accountId);
            }
        }
        return Map.of("message", GENERIC_REQUEST_MESSAGE);
    }

    @Transactional(noRollbackFor = ApiProblem.class)
    public Map<String, Object> reset(String role, String identifier, String phone,
                                    String code, String newPassword) {
        String normalizedRole = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (!List.of("WORKER", "HR").contains(normalizedRole)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_REQUEST");
        }
        requirePassword(newPassword);
        if (identifier == null || identifier.isBlank()
                || ("WORKER".equals(normalizedRole)
                && (phone == null || !phone.matches("07\\d{8}")))
                || code == null || !code.matches("\\d{10}")) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_CODE");
        }
        Long accountId = findAccount(normalizedRole, identifier.trim(), phone);
        if (accountId == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_CODE");

        List<Map<String, Object>> requests = jdbc.query(
                "SELECT id,reset_code_hash,failed_attempts FROM password_reset_requests "
                        + "WHERE account_id=? AND status='APPROVED' "
                        + "AND reset_expires_at>CURRENT_TIMESTAMP "
                        + "AND failed_attempts<5 ORDER BY id DESC LIMIT 1 FOR UPDATE",
                (rs, row) -> Map.<String, Object>of(
                        "id", rs.getLong("id"),
                        "hash", rs.getString("reset_code_hash"),
                        "failedAttempts", rs.getInt("failed_attempts")),
                accountId);
        if (requests.isEmpty()) throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_CODE");

        Map<String, Object> reset = requests.get(0);
        long requestId = ((Number) reset.get("id")).longValue();
        if (!passwordEncoder.matches(code, (String) reset.get("hash"))) {
            int failedAttempts = ((Number) reset.get("failedAttempts")).intValue() + 1;
            jdbc.update("UPDATE password_reset_requests SET failed_attempts=?,"
                            + "status=IF(? >= 5,'EXPIRED',status) WHERE id=?",
                    failedAttempts, failedAttempts, requestId);
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_CODE");
        }

        jdbc.update("UPDATE accounts SET password_hash=? WHERE id=? AND role IN ('WORKER','HR')",
                passwordEncoder.encode(newPassword), accountId);
        jdbc.update("UPDATE password_reset_requests SET status='COMPLETED',completed_at="
                        + "CURRENT_TIMESTAMP,reset_code_hash=NULL WHERE id=?",
                requestId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'ACCOUNT', ?, 'PASSWORD_RESET')",
                accountId, accountId);
        return Map.of("status", "COMPLETED");
    }

    @Transactional
    public Map<String, Object> pendingRequests() {
        List<Map<String, Object>> requests = jdbc.query(
                "SELECT pr.id,pr.status,pr.created_at AS createdAt,"
                        + "pr.reset_expires_at AS expiresAt,a.role,"
                        + "COALESCE(a.username,c.name,a.email,'Account') AS identifier,"
                        + "a.email,w.phone,c.name AS companyName "
                        + "FROM password_reset_requests pr "
                        + "JOIN accounts a ON a.id=pr.account_id "
                        + "LEFT JOIN workers w ON w.account_id=a.id "
                        + "LEFT JOIN hr_accounts h ON h.account_id=a.id "
                        + "LEFT JOIN companies c ON c.id=h.company_id "
                        + "WHERE pr.status IN ('PENDING','APPROVED') "
                        + "AND a.role IN ('WORKER','HR') "
                        + "ORDER BY pr.created_at ASC,pr.id ASC",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("status", safe(rs.getString("status"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                        Map.entry("expiresAt", rs.getTimestamp("expiresAt") == null ? ""
                                : rs.getTimestamp("expiresAt").toInstant().toString()),
                        Map.entry("role", safe(rs.getString("role"))),
                        Map.entry("identifier", safe(rs.getString("identifier"))),
                        Map.entry("email", safe(rs.getString("email"))),
                        Map.entry("phone", safe(rs.getString("phone"))),
                        Map.entry("companyName", safe(rs.getString("companyName")))));
        return Map.of("requests", requests);
    }

    @Transactional
    public Map<String, Object> issueCode(long requestId, long adminId) {
        List<Long> requestAccounts = jdbc.query(
                "SELECT account_id FROM password_reset_requests "
                        + "WHERE id=? AND status IN ('PENDING','APPROVED') FOR UPDATE",
                (rs, row) -> rs.getLong("account_id"), requestId);
        if (requestAccounts.isEmpty()) {
            throw problem(HttpStatus.NOT_FOUND, "RESET_REQUEST_NOT_FOUND");
        }
        long accountId = requestAccounts.get(0);
        String role = jdbc.queryForObject(
                "SELECT role FROM accounts WHERE id=?", String.class, accountId);
        if (!List.of("WORKER", "HR").contains(role)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RESET_REQUEST");
        }
        String code = String.format(Locale.ROOT, "%010d", RANDOM.nextLong(10_000_000_000L));
        jdbc.update("UPDATE password_reset_requests SET status='APPROVED',reset_code_hash=?,"
                        + "reset_expires_at=CURRENT_TIMESTAMP+INTERVAL 30 MINUTE,"
                        + "failed_attempts=0,reviewed_at=CURRENT_TIMESTAMP,reviewed_by=? "
                        + "WHERE id=?",
                passwordEncoder.encode(code), adminId, requestId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'ACCOUNT', ?, 'PASSWORD_RESET_CODE_ISSUED')",
                adminId, accountId);
        return Map.of("code", code, "expiresInMinutes", 30);
    }

    @Transactional
    public void deny(long requestId, long adminId) {
        List<Long> requestAccounts = jdbc.query(
                "SELECT account_id FROM password_reset_requests "
                        + "WHERE id=? AND status IN ('PENDING','APPROVED') FOR UPDATE",
                (rs, row) -> rs.getLong("account_id"), requestId);
        if (requestAccounts.isEmpty()) {
            throw problem(HttpStatus.NOT_FOUND, "RESET_REQUEST_NOT_FOUND");
        }
        long accountId = requestAccounts.get(0);
        jdbc.update("UPDATE password_reset_requests SET status='DENIED',reset_code_hash=NULL,"
                        + "reset_expires_at=NULL,reviewed_at=CURRENT_TIMESTAMP,reviewed_by=? "
                        + "WHERE id=?",
                adminId, requestId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'ACCOUNT', ?, 'PASSWORD_RESET_DENIED')",
                adminId, accountId);
    }

    private Long findAccount(String role, String identifier, String phone) {
        if ("WORKER".equals(role)) {
            List<Long> ids = jdbc.query(
                    "SELECT a.id FROM accounts a JOIN workers w ON w.account_id=a.id "
                            + "WHERE a.role='WORKER' AND a.active=TRUE "
                            + "AND a.username=? AND w.phone=?",
                    (rs, row) -> rs.getLong(1), identifier, phone);
            return ids.size() == 1 ? ids.get(0) : null;
        }
        List<Long> ids = jdbc.query(
                "SELECT a.id FROM accounts a "
                        + "JOIN hr_accounts h ON h.account_id=a.id "
                        + "JOIN companies c ON c.id=h.company_id "
                        + "WHERE a.role='HR' AND a.active=TRUE AND c.name=?",
                (rs, row) -> rs.getLong(1), identifier);
        return ids.size() == 1 ? ids.get(0) : null;
    }

    private void requirePassword(String password) {
        if (password == null || !PASSWORD.matcher(password).matches()) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD");
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }
}
