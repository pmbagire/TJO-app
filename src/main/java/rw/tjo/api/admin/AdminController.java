package rw.tjo.api.admin;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import rw.tjo.api.web.ApiProblem;

import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class AdminController {
    private final JdbcTemplate jdbc;

    public AdminController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/admin/dashboard")
    public Map<String, Object> dashboard() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("pendingCompanies", count("SELECT COUNT(*) FROM companies "
                + "WHERE verification_status IN ('PENDING','UNVERIFIED')"));
        summary.put("pendingAppeals", count("SELECT COUNT(*) FROM company_appeals "
                + "WHERE status='PENDING'"));
        summary.put("companies", count("SELECT COUNT(*) FROM companies"));
        summary.put("jobs", count("SELECT COUNT(*) FROM jobs"));
        summary.put("applications", count("SELECT COUNT(*) FROM applications"));
        summary.put("activeAssignments", count("SELECT COUNT(*) FROM employment_assignments "
                + "WHERE status='ACTIVE'"));
        summary.put("companyReports", count("SELECT COUNT(*) FROM company_reports"));
        summary.put("passwordResetRequests", count(
                "SELECT COUNT(*) FROM password_reset_requests "
                        + "WHERE status IN ('PENDING','APPROVED')"));
        summary.put("activities", activityRows());
        return Map.of("data", summary);
    }

    @GetMapping("/admin/company-reports")
    public Map<String, Object> companyReports(
            @RequestParam(name = "offset", defaultValue = "0") int offset,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        if (offset < 0 || limit < 1 || limit > 200) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_REPORT_PAGE");
        }
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM company_reports", Long.class);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT cr.id,cr.company_id AS companyId,cr.job_id AS jobId,"
                        + "cr.reason_code AS reasonCode,cr.details,cr.created_at AS createdAt,"
                        + "c.name AS companyName,j.title AS jobTitle,"
                        + "COALESCE(a.username,'Worker') AS workerName "
                        + "FROM company_reports cr JOIN companies c ON c.id=cr.company_id "
                        + "JOIN jobs j ON j.id=cr.job_id "
                        + "JOIN accounts a ON a.id=cr.worker_id "
                        + "ORDER BY cr.created_at DESC,cr.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("companyId", rs.getLong("companyId")),
                        Map.entry("jobId", rs.getLong("jobId")),
                        Map.entry("companyName", safe(rs.getString("companyName"))),
                        Map.entry("jobTitle", safe(rs.getString("jobTitle"))),
                        Map.entry("workerName", safe(rs.getString("workerName"))),
                        Map.entry("reasonCode", safe(rs.getString("reasonCode"))),
                        Map.entry("details", safe(rs.getString("details"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString())),
                limit, offset);
        return Map.of("data", Map.of("reports", rows, "total",
                total == null ? 0L : total, "offset", offset, "limit", limit));
    }

    @GetMapping("/admin/activities")
    public Map<String, Object> activities(
            @RequestParam(name = "category", defaultValue = "ALL") String category,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "offset", defaultValue = "0") int offset,
            @RequestParam(name = "limit", defaultValue = "100") int limit) {
        String normalizedCategory = category.trim().toUpperCase();
        if (!List.of("ALL", "WORKERS", "COMPANIES", "JOBS", "APPLICATIONS", "APPEALS")
                .contains(normalizedCategory)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_CATEGORY");
        }
        if (offset < 0 || limit < 1 || limit > 200) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_PAGE");
        }

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> parameters = new ArrayList<>();
        switch (normalizedCategory) {
            case "WORKERS":
                where.append(" AND (a.role='WORKER' OR l.entity_type IN "
                        + "('EMPLOYMENT','ATTENDANCE','PERFORMANCE'))");
                break;
            case "COMPANIES":
                where.append(" AND (a.role='HR' OR l.entity_type IN "
                        + "('COMPANY','COMPANY_APPEAL'))");
                break;
            case "JOBS":
                where.append(" AND l.entity_type='JOB'");
                break;
            case "APPLICATIONS":
                where.append(" AND l.entity_type='APPLICATION'");
                break;
            case "APPEALS":
                where.append(" AND l.entity_type='COMPANY_APPEAL'");
                break;
            default:
                break;
        }
        Date fromDate = parseActivityDate(from);
        Date toDate = parseActivityDate(to);
        if (fromDate != null) {
            where.append(" AND l.created_at>=?");
            parameters.add(fromDate);
        }
        if (toDate != null) {
            where.append(" AND l.created_at<?");
            parameters.add(Date.valueOf(toDate.toLocalDate().plusDays(1)));
        }
        if (fromDate != null && toDate != null && fromDate.after(toDate)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_DATE_RANGE");
        }

        String joins = " FROM audit_logs l JOIN accounts a ON a.id=l.account_id";
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + joins + where, Long.class,
                parameters.toArray());
        List<Object> pageParameters = new ArrayList<>(parameters);
        pageParameters.add(limit);
        pageParameters.add(offset);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT l.id,l.entity_type AS entityType,l.entity_id AS entityId,"
                        + "l.action_code AS action,l.reason,l.created_at AS createdAt,"
                        + "COALESCE(a.username,a.email,'Account') AS actor"
                        + joins + where + " ORDER BY l.created_at DESC,l.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("entityType", safe(rs.getString("entityType"))),
                        Map.entry("entityId", rs.getLong("entityId")),
                        Map.entry("action", safe(rs.getString("action"))),
                        Map.entry("reason", safe(rs.getString("reason"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                        Map.entry("actor", safe(rs.getString("actor")))),
                pageParameters.toArray());
        return Map.of("data", Map.of("activities", rows, "total",
                total == null ? 0L : total, "offset", offset, "limit", limit));
    }

    @GetMapping("/admin/companies")
    public Map<String, Object> pendingCompanies() {
        List<Map<String, Object>> companies = jdbc.query(
                "SELECT c.id,c.name,c.description,c.verification_status AS status,"
                        + "c.verification_reason AS decisionReason,c.created_at AS createdAt,"
                        + "a.email,p.name AS province,d.name AS district,s.name AS sector "
                        + "FROM companies c JOIN hr_accounts h ON h.company_id=c.id "
                        + "JOIN accounts a ON a.id=h.account_id "
                        + "JOIN sectors s ON s.id=c.sector_id "
                        + "JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id "
                        + "WHERE c.verification_status IN ('PENDING','UNVERIFIED') "
                        + "ORDER BY c.created_at ASC,c.id ASC",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("name", safe(rs.getString("name"))),
                        Map.entry("description", safe(rs.getString("description"))),
                        Map.entry("status", safe(rs.getString("status"))),
                        Map.entry("decisionReason", safe(rs.getString("decisionReason"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                        Map.entry("email", safe(rs.getString("email"))),
                        Map.entry("province", safe(rs.getString("province"))),
                        Map.entry("district", safe(rs.getString("district"))),
                        Map.entry("sector", safe(rs.getString("sector")))));
        return Map.of("data", Map.of("companies", companies));
    }

    @Transactional
    @PostMapping("/admin/companies/{companyId}/decision")
    public Map<String, Object> decideCompany(@PathVariable long companyId,
                                              @RequestBody DecisionRequest request,
                                              Authentication authentication) {
        String status = request.status();
        if (!List.of("VERIFIED", "REJECTED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_COMPANY_DECISION");
        }
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "DECISION_REASON_REQUIRED");
        }
        int changed = jdbc.update("UPDATE companies SET verification_status=?,"
                        + "verification_reason=? WHERE id=?",
                status, reason.isBlank() ? null : reason, companyId);
        if (changed == 0) throw problem(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND");
        audit(authentication, "COMPANY", companyId, "COMPANY_" + status, reason);
        notifyCompany(companyId, "COMPANY_VERIFICATION_" + status, reason);
        return Map.of("data", Map.of("status", status));
    }

    @GetMapping("/admin/appeals")
    public Map<String, Object> appeals() {
        List<Map<String, Object>> appeals = jdbc.query(
                "SELECT ap.id,ap.company_id AS companyId,ap.reason,ap.status,"
                        + "ap.decision_reason AS decisionReason,ap.created_at AS createdAt,"
                        + "c.name AS companyName,a.email,p.name AS province,d.name AS district,"
                        + "s.name AS sector FROM company_appeals ap "
                        + "JOIN companies c ON c.id=ap.company_id "
                        + "JOIN hr_accounts h ON h.company_id=c.id "
                        + "JOIN accounts a ON a.id=h.account_id "
                        + "JOIN sectors s ON s.id=c.sector_id "
                        + "JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id "
                        + "WHERE ap.status='PENDING' ORDER BY ap.created_at ASC,ap.id ASC",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("companyId", rs.getLong("companyId")),
                        Map.entry("companyName", safe(rs.getString("companyName"))),
                        Map.entry("email", safe(rs.getString("email"))),
                        Map.entry("reason", safe(rs.getString("reason"))),
                        Map.entry("status", safe(rs.getString("status"))),
                        Map.entry("decisionReason", safe(rs.getString("decisionReason"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                        Map.entry("province", safe(rs.getString("province"))),
                        Map.entry("district", safe(rs.getString("district"))),
                        Map.entry("sector", safe(rs.getString("sector")))));
        return Map.of("data", Map.of("appeals", appeals));
    }

    @Transactional
    @PostMapping("/admin/appeals/{appealId}/decision")
    public Map<String, Object> decideAppeal(@PathVariable long appealId,
                                             @RequestBody DecisionRequest request,
                                             Authentication authentication) {
        if (!List.of("APPROVED", "REJECTED").contains(request.status())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_APPEAL_DECISION");
        }
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "DECISION_REASON_REQUIRED");
        }
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT company_id AS companyId FROM company_appeals "
                        + "WHERE id=? AND status='PENDING' FOR UPDATE",
                (rs, row) -> Map.<String, Object>of("companyId", rs.getLong("companyId")),
                appealId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "APPEAL_NOT_FOUND");
        long companyId = ((Number) rows.get(0).get("companyId")).longValue();
        jdbc.update("UPDATE company_appeals SET status=?,decision_reason=?,"
                        + "decided_at=CURRENT_TIMESTAMP WHERE id=?",
                request.status(), reason.isBlank() ? null : reason, appealId);
        if ("APPROVED".equals(request.status())) {
            jdbc.update("UPDATE companies SET verification_status='VERIFIED',"
                    + "verification_reason=NULL WHERE id=?", companyId);
        } else {
            jdbc.update("UPDATE companies SET verification_reason=? WHERE id=?",
                    reason, companyId);
        }
        audit(authentication, "COMPANY_APPEAL", appealId,
                "APPEAL_" + request.status(), reason);
        notifyCompany(companyId, "COMPANY_APPEAL_" + request.status(), reason);
        return Map.of("data", Map.of("status", request.status()));
    }

    @Transactional
    @PostMapping("/hr/company/appeal")
    public Map<String, Object> submitAppeal(@RequestBody AppealRequest request,
                                             Authentication authentication) {
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.isBlank() || reason.length() > 1000) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_APPEAL_REASON");
        }
        long accountId = accountId(authentication);
        Long companyId = jdbc.queryForObject(
                "SELECT company_id FROM hr_accounts WHERE account_id=?", Long.class, accountId);
        if (companyId == null) throw problem(HttpStatus.FORBIDDEN, "COMPANY_ACCESS_DENIED");
        String status = jdbc.queryForObject(
                "SELECT verification_status FROM companies WHERE id=?", String.class, companyId);
        if (!"REJECTED".equals(status)) {
            throw problem(HttpStatus.CONFLICT, "COMPANY_NOT_REJECTED");
        }
        Integer pending = jdbc.queryForObject(
                "SELECT COUNT(*) FROM company_appeals WHERE company_id=? AND status='PENDING'",
                Integer.class, companyId);
        if (pending != null && pending > 0) {
            throw problem(HttpStatus.CONFLICT, "APPEAL_ALREADY_PENDING");
        }
        jdbc.update("INSERT INTO company_appeals(company_id,submitted_by,reason) VALUES(?,?,?)",
                companyId, accountId, reason);
        long appealId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        audit(authentication, "COMPANY_APPEAL", appealId, "APPEAL_SUBMITTED", reason);
        return Map.of("data", Map.of("id", appealId, "status", "PENDING"));
    }

    private List<Map<String, Object>> activityRows() {
        return jdbc.query("SELECT l.id,l.entity_type AS entityType,l.entity_id AS entityId,"
                        + "l.action_code AS action,l.reason,l.created_at AS createdAt,"
                        + "COALESCE(a.username,a.email,'Account') AS actor "
                        + "FROM audit_logs l JOIN accounts a ON a.id=l.account_id "
                        + "ORDER BY l.created_at DESC,l.id DESC LIMIT 100",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("entityType", safe(rs.getString("entityType"))),
                        Map.entry("entityId", rs.getLong("entityId")),
                        Map.entry("action", safe(rs.getString("action"))),
                        Map.entry("reason", safe(rs.getString("reason"))),
                        Map.entry("createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                        Map.entry("actor", safe(rs.getString("actor")))));
    }

    private void audit(Authentication authentication, String type, long id,
                       String action, String reason) {
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason) "
                        + "VALUES(?,?,?,?,?)",
                accountId(authentication), type, id, action, reason);
    }

    private void notifyCompany(long companyId, String type, String reason) {
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json) "
                        + "SELECT account_id,?,JSON_OBJECT('reason',?) FROM hr_accounts "
                        + "WHERE company_id=?", type, reason, companyId);
    }

    private long accountId(Authentication authentication) {
        return Long.parseLong(authentication.getName());
    }

    private Long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private Date parseActivityDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Date.valueOf(LocalDate.parse(value.trim()));
        } catch (DateTimeParseException exception) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_DATE");
        }
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }

    public record DecisionRequest(String status, String reason) { }
    public record AppealRequest(String reason) { }
}
