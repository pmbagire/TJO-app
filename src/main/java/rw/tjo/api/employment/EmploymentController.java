package rw.tjo.api.employment;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import rw.tjo.api.web.ApiProblem;

import java.sql.Date;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
public class EmploymentController {
    private final JdbcTemplate jdbc;

    public EmploymentController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/worker/employment")
    public Map<String, Object> workerEmployment(Authentication authentication) {
        long workerId = accountId(authentication);
        List<Map<String, Object>> assignments = jdbc.query(
                assignmentSelect() + " WHERE e.worker_id=? ORDER BY "
                        + "CASE WHEN e.status='ACTIVE' THEN 0 ELSE 1 END,e.start_date DESC",
                (rs, row) -> assignmentMap(rs), workerId);
        return Map.of("data", Map.of("assignments", assignments));
    }

    @GetMapping("/hr/employees")
    public Map<String, Object> companyEmployees(Authentication authentication) {
        long companyId = companyId(authentication);
        List<Map<String, Object>> assignments = jdbc.query(
                assignmentSelect() + " WHERE j.company_id=? ORDER BY "
                        + "CASE WHEN e.status='ACTIVE' THEN 0 ELSE 1 END,e.start_date DESC",
                (rs, row) -> assignmentMap(rs), companyId);
        return Map.of("data", Map.of("employees", assignments));
    }

    @GetMapping("/hr/employment/{assignmentId}/extensions")
    public Map<String, Object> extensionHistory(@PathVariable long assignmentId,
                                                 Authentication authentication) {
        ownedAssignment(assignmentId, companyId(authentication));
        return getExtensions(assignmentId);
    }

    @GetMapping("/worker/employment/{assignmentId}/extensions")
    public Map<String, Object> workerExtensionHistory(@PathVariable long assignmentId,
                                                      Authentication authentication) {
        long workerId = accountId(authentication);
        List<Long> rows = jdbc.query(
                "SELECT id FROM employment_assignments WHERE id=? AND worker_id=?",
                (rs, row) -> rs.getLong("id"), assignmentId, workerId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "ASSIGNMENT_NOT_FOUND");
        return getExtensions(assignmentId);
    }

    private Map<String, Object> getExtensions(long assignmentId) {
        List<Map<String, Object>> extensions = jdbc.query(
                "SELECT previous_end_date,new_end_date,reason,created_at "
                        + "FROM contract_extensions WHERE assignment_id=? ORDER BY created_at DESC",
                (rs, row) -> {
                    Map<String, Object> map = new java.util.HashMap<>();
                    map.put("previousEndDate", rs.getDate("previous_end_date") != null ? rs.getDate("previous_end_date").toString() : "");
                    map.put("newEndDate", rs.getDate("new_end_date") != null ? rs.getDate("new_end_date").toString() : "");
                    map.put("reason", rs.getString("reason") != null ? rs.getString("reason") : "");
                    map.put("createdAt", rs.getTimestamp("created_at") != null ? rs.getTimestamp("created_at").toInstant().toString() : "");
                    return map;
                },
                assignmentId);
        return Map.of("data", Map.of("extensions", extensions));
    }

    @Transactional
    @PostMapping("/hr/employment/{assignmentId}/attendance")
    public Map<String, Object> recordAttendance(@PathVariable long assignmentId,
                                                 @RequestBody AttendanceRequest request,
                                                 Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_ATTENDANCE");
        long actor = accountId(authentication);
        Map<String, Object> assignment = ownedAssignment(assignmentId, companyId(authentication));
        if (!"ACTIVE".equals(assignment.get("status"))) {
            throw problem(HttpStatus.CONFLICT, "ASSIGNMENT_NOT_ACTIVE");
        }
        LocalDate day = parseDate(request.date(), "INVALID_ATTENDANCE_DATE");
        if (day.isAfter(LocalDate.now())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ATTENDANCE_DATE");
        }
        String status = attendanceStatus(request.status());
        try {
            jdbc.update("INSERT INTO attendance_records(assignment_id,attendance_date,status,"
                            + "recorded_by,remarks) VALUES(?,?,?,?,?)",
                    assignmentId, Date.valueOf(day), status, actor, trimToNull(request.remarks()));
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            throw problem(HttpStatus.CONFLICT, "ATTENDANCE_ALREADY_RECORDED");
        }
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('date',?,'status',?))",
                actor, "ATTENDANCE", assignmentId, "ATTENDANCE_RECORDED",
                trimToNull(request.remarks()), day.toString(), status);
        notifyWorker((long) assignment.get("workerId"), "ATTENDANCE_UPDATED",
                "ASSIGNMENT", assignmentId, "assignmentId", assignmentId,
                "date", day.toString(), "status", status);
        return Map.of("data", Map.of("status", "RECORDED"));
    }

    @Transactional
    @PutMapping("/hr/employment/{assignmentId}/attendance/{date}")
    public Map<String, Object> correctAttendance(@PathVariable long assignmentId,
                                                  @PathVariable String date,
                                                  @RequestBody AttendanceCorrectionRequest request,
                                                  Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_ATTENDANCE");
        long actor = accountId(authentication);
        ownedAssignment(assignmentId, companyId(authentication));
        LocalDate day = parseDate(date, "INVALID_ATTENDANCE_DATE");
        String status = attendanceStatus(request.status());
        if (request.reason() == null || request.reason().isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "CORRECTION_REASON_REQUIRED");
        }
        List<Map<String, Object>> previousRows = jdbc.query(
                "SELECT status,remarks FROM attendance_records WHERE assignment_id=? "
                        + "AND attendance_date=?",
                (rs, row) -> Map.of("status", rs.getString("status"),
                        "remarks", rs.getString("remarks") == null ? "" : rs.getString("remarks")),
                assignmentId, Date.valueOf(day));
        if (previousRows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "ATTENDANCE_NOT_FOUND");
        Map<String, Object> previous = previousRows.get(0);
        jdbc.update("UPDATE attendance_records SET status=?,remarks=?,recorded_by=? "
                        + "WHERE assignment_id=? AND attendance_date=?",
                status, trimToNull(request.remarks()), actor, assignmentId, Date.valueOf(day));
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('date',?,'oldStatus',?,"
                        + "'newStatus',?,'oldRemarks',?,'newRemarks',?))",
                actor, "ATTENDANCE", assignmentId, "ATTENDANCE_CORRECTED", request.reason(),
                day.toString(), previous.get("status"), status, previous.get("remarks"),
                request.remarks() == null ? "" : request.remarks());
        Map<String, Object> assignment = ownedAssignment(assignmentId, companyId(authentication));
        notifyWorker((long) assignment.get("workerId"), "ATTENDANCE_UPDATED",
                "ASSIGNMENT", assignmentId, "assignmentId", assignmentId,
                "date", day.toString(), "status", status);
        return Map.of("data", Map.of("status", "CORRECTED"));
    }

    @Transactional
    @PostMapping("/hr/employment/{assignmentId}/extensions")
    public Map<String, Object> extendAssignment(@PathVariable long assignmentId,
                                                 @RequestBody ExtensionRequest request,
                                                 Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_EXTENSION");
        long actor = accountId(authentication);
        Map<String, Object> assignment = ownedAssignment(assignmentId, companyId(authentication));
        if (!"ACTIVE".equals(assignment.get("status"))) {
            throw problem(HttpStatus.CONFLICT, "ASSIGNMENT_NOT_ACTIVE");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "EXTENSION_REASON_REQUIRED");
        }
        LocalDate previousEnd = (LocalDate) assignment.get("currentEndDate");
        LocalDate newEnd = parseDate(request.newEndDate(), "INVALID_EXTENSION_DATE");
        if (!newEnd.isAfter(previousEnd)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_EXTENSION_DATE");
        }
        jdbc.update("INSERT INTO contract_extensions(assignment_id,previous_end_date,new_end_date,"
                        + "reason,approved_by) VALUES(?,?,?,?,?)",
                assignmentId, Date.valueOf(previousEnd), Date.valueOf(newEnd),
                request.reason().trim(), actor);
        jdbc.update("UPDATE employment_assignments SET current_end_date=? WHERE id=? AND status='ACTIVE'",
                Date.valueOf(newEnd), assignmentId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('previousEndDate',?,"
                        + "'newEndDate',?))",
                actor, "EMPLOYMENT", assignmentId, "CONTRACT_EXTENDED", request.reason().trim(),
                previousEnd.toString(), newEnd.toString());
        notifyWorker((long) assignment.get("workerId"), "CONTRACT_EXTENDED",
                "ASSIGNMENT", assignmentId, "newEndDate", newEnd.toString());
        return Map.of("data", Map.of("status", "EXTENDED", "currentEndDate", newEnd.toString()));
    }

    @Transactional
    @PostMapping("/hr/employment/{assignmentId}/performance")
    public Map<String, Object> submitPerformance(@PathVariable long assignmentId,
                                                  @RequestBody PerformanceRequest request,
                                                  Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_PERFORMANCE");
        long actor = accountId(authentication);
        Map<String, Object> assignment = ownedAssignment(assignmentId, companyId(authentication));
        if ("ACTIVE".equals(assignment.get("status"))) {
            throw problem(HttpStatus.CONFLICT, "ASSIGNMENT_STILL_ACTIVE");
        }
        int[] scores = {request.quality(), request.punctuality(), request.reliability(),
                request.teamwork(), request.conduct(), request.taskCompletion()};
        for (int score : scores) {
            if (score < 1 || score > 10) {
                throw problem(HttpStatus.BAD_REQUEST, "INVALID_PERFORMANCE_RATING");
            }
        }
        if (exists("SELECT COUNT(*) FROM performance_evaluations WHERE assignment_id=?",
                assignmentId)) {
            throw problem(HttpStatus.CONFLICT, "PERFORMANCE_ALREADY_RECORDED");
        }
        double overall = java.util.Arrays.stream(scores).average().orElseThrow();
        jdbc.update("INSERT INTO performance_evaluations(assignment_id,quality,punctuality,"
                        + "reliability,teamwork,conduct,task_completion,overall_rating,feedback,"
                        + "rated_by) VALUES(?,?,?,?,?,?,?,?,?,?)",
                assignmentId, scores[0], scores[1], scores[2], scores[3], scores[4], scores[5],
                Math.round(overall * 10.0) / 10.0, trimToNull(request.feedback()), actor);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('overallRating',?))",
                actor, "PERFORMANCE", assignmentId, "PERFORMANCE_RECORDED",
                trimToNull(request.feedback()), Math.round(overall * 10.0) / 10.0);
        notifyWorker((long) assignment.get("workerId"), "NEW_PERFORMANCE_RATING",
                "ASSIGNMENT", assignmentId, "rating", Math.round(overall * 10.0) / 10.0);
        return Map.of("data", Map.of("status", "RECORDED",
                "overallRating", Math.round(overall * 10.0) / 10.0));
    }

    @Transactional
    @PostMapping("/hr/employment/{assignmentId}/release")
    public Map<String, Object> releaseAssignment(@PathVariable long assignmentId,
                                                  @RequestBody ReleaseRequest request,
                                                  Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_RELEASE");
        long actor = accountId(authentication);
        Map<String, Object> assignment = ownedAssignment(assignmentId, companyId(authentication));
        if (!"ACTIVE".equals(assignment.get("status"))) {
            throw problem(HttpStatus.CONFLICT, "ASSIGNMENT_ALREADY_ENDED");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "RELEASE_REASON_REQUIRED");
        }
        String status = request.status();
        if (status == null || !List.of("COMPLETED", "RELEASED_EARLY", "TERMINATED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RELEASE_STATUS");
        }
        LocalDate releaseDate = parseDate(request.releaseDate(), "INVALID_RELEASE_DATE");
        if (releaseDate.isAfter(LocalDate.now())
                || releaseDate.isBefore((LocalDate) assignment.get("startDate"))) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RELEASE_DATE");
        }
        jdbc.update("UPDATE employment_assignments SET status=?,released_at=?,release_reason=? "
                        + "WHERE id=? AND status='ACTIVE'",
                status, Date.valueOf(releaseDate), request.reason().trim(), assignmentId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('status',?,'releaseDate',?))",
                actor, "EMPLOYMENT", assignmentId, "WORKER_RELEASED", request.reason().trim(),
                status, releaseDate.toString());
        notifyWorker((long) assignment.get("workerId"), "ASSIGNMENT_RELEASED",
                "ASSIGNMENT", assignmentId, "status", status);
        return Map.of("data", Map.of("status", status, "releaseDate", releaseDate.toString()));
    }

    @Transactional
    @PostMapping("/hr/employment/bulk-release")
    public Map<String, Object> bulkRelease(@RequestBody BulkReleaseRequest request,
                                           Authentication authentication) {
        if (request == null || request.assignmentIds() == null
                || request.assignmentIds().isEmpty() || request.assignmentIds().size() > 100) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_BULK_RELEASE");
        }
        String status = request.status();
        if (status == null || !List.of("COMPLETED", "RELEASED_EARLY", "TERMINATED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RELEASE_STATUS");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "RELEASE_REASON_REQUIRED");
        }
        LocalDate releaseDate = parseDate(request.releaseDate(), "INVALID_RELEASE_DATE");
        if (releaseDate.isAfter(LocalDate.now())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_RELEASE_DATE");
        }
        Set<Long> assignmentIds = new LinkedHashSet<>(request.assignmentIds());
        if (assignmentIds.contains(null)) throw problem(HttpStatus.BAD_REQUEST, "INVALID_BULK_RELEASE");
        long companyId = companyId(authentication);
        long actor = accountId(authentication);
        for (Long assignmentId : assignmentIds) {
            Map<String, Object> assignment = ownedAssignment(assignmentId, companyId);
            if (!"ACTIVE".equals(assignment.get("status"))
                    || releaseDate.isBefore((LocalDate) assignment.get("startDate"))) {
                throw problem(HttpStatus.CONFLICT, "BULK_RELEASE_ASSIGNMENT_NOT_ACTIVE");
            }
            jdbc.update("UPDATE employment_assignments SET status=?,released_at=?,release_reason=? "
                            + "WHERE id=? AND status='ACTIVE'",
                    status, Date.valueOf(releaseDate), request.reason().trim(), assignmentId);
            jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                            + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('status',?,'releaseDate',?))",
                    actor, "EMPLOYMENT", assignmentId, "WORKER_RELEASED",
                    request.reason().trim(), status, releaseDate.toString());
            notifyWorker((long) assignment.get("workerId"), "ASSIGNMENT_RELEASED",
                    "ASSIGNMENT", assignmentId, "status", status);
        }
        return Map.of("data", Map.of("status", status, "releasedCount", assignmentIds.size(),
                "releaseDate", releaseDate.toString()));
    }

    private String assignmentSelect() {
        return "SELECT e.id,e.worker_id AS workerId,e.job_id AS jobId,e.start_date AS startDate,"
                + "e.original_end_date AS originalEndDate,e.current_end_date AS currentEndDate,"
                + "e.status,e.released_at AS releasedAt,e.release_reason AS releaseReason,"
                + "j.title AS jobTitle,c.id AS companyId,c.name AS companyName,ac.username,"
                + "(SELECT COUNT(*) FROM attendance_records ar WHERE ar.assignment_id=e.id) "
                + "AS scheduledDays,(SELECT SUM(ar.status='PRESENT' OR ar.status='LATE') "
                + "FROM attendance_records ar WHERE ar.assignment_id=e.id) AS presentDays,"
                + "(SELECT SUM(ar.status='ABSENT') FROM attendance_records ar "
                + "WHERE ar.assignment_id=e.id) AS absentDays,"
                + "(SELECT SUM(ar.status='LATE') FROM attendance_records ar "
                + "WHERE ar.assignment_id=e.id) AS lateDays,"
                + "(SELECT overall_rating FROM performance_evaluations pe "
                + "WHERE pe.assignment_id=e.id) AS rating,"
                + "(SELECT feedback FROM performance_evaluations pe "
                + "WHERE pe.assignment_id=e.id) AS feedback "
                + "FROM employment_assignments e JOIN jobs j ON j.id=e.job_id "
                + "JOIN companies c ON c.id=j.company_id JOIN accounts ac ON ac.id=e.worker_id";
    }

    private Map<String, Object> assignmentMap(java.sql.ResultSet rs)
            throws java.sql.SQLException {
        return Map.ofEntries(Map.entry("id", rs.getLong("id")),
                Map.entry("workerId", rs.getLong("workerId")),
                Map.entry("jobId", rs.getLong("jobId")),
                Map.entry("jobTitle", rs.getString("jobTitle")),
                Map.entry("companyName", rs.getString("companyName")),
                Map.entry("username", rs.getString("username") == null ? "" : rs.getString("username")),
                Map.entry("startDate", rs.getDate("startDate").toString()),
                Map.entry("originalEndDate", rs.getDate("originalEndDate").toString()),
                Map.entry("currentEndDate", rs.getDate("currentEndDate").toString()),
                Map.entry("status", rs.getString("status")),
                Map.entry("releasedAt", rs.getDate("releasedAt") == null
                        ? "" : rs.getDate("releasedAt").toString()),
                Map.entry("releaseReason", rs.getString("releaseReason") == null
                        ? "" : rs.getString("releaseReason")),
                Map.entry("scheduledDays", rs.getInt("scheduledDays")),
                Map.entry("presentDays", rs.getObject("presentDays") == null
                        ? 0 : rs.getInt("presentDays")),
                Map.entry("absentDays", rs.getObject("absentDays") == null
                        ? 0 : rs.getInt("absentDays")),
                Map.entry("lateDays", rs.getObject("lateDays") == null
                        ? 0 : rs.getInt("lateDays")),
                Map.entry("rating", rs.getObject("rating") == null ? "" : rs.getBigDecimal("rating")),
                Map.entry("feedback", rs.getString("feedback") == null ? "" : rs.getString("feedback")));
    }

    private Map<String, Object> ownedAssignment(long id, long companyId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT e.id,e.worker_id AS workerId,e.status,e.start_date AS startDate,"
                        + "e.current_end_date AS currentEndDate FROM employment_assignments e "
                        + "JOIN jobs j ON j.id=e.job_id WHERE e.id=? AND j.company_id=? FOR UPDATE",
                (rs, row) -> Map.of("id", rs.getLong("id"),
                        "workerId", rs.getLong("workerId"), "status", rs.getString("status"),
                        "startDate", rs.getDate("startDate").toLocalDate(),
                        "currentEndDate", rs.getDate("currentEndDate").toLocalDate()),
                id, companyId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "ASSIGNMENT_NOT_FOUND");
        return rows.get(0);
    }

    private long accountId(Authentication authentication) {
        return Long.parseLong(authentication.getName());
    }

    private long companyId(Authentication authentication) {
        try {
            Long company = jdbc.queryForObject(
                    "SELECT company_id FROM hr_accounts WHERE account_id=?",
                    Long.class, accountId(authentication));
            if (company == null) throw problem(HttpStatus.FORBIDDEN, "COMPANY_ACCESS_DENIED");
            return company;
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw problem(HttpStatus.FORBIDDEN, "COMPANY_ACCESS_DENIED");
        }
    }

    private LocalDate parseDate(String value, String code) {
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException exception) {
            throw problem(HttpStatus.BAD_REQUEST, code);
        }
    }

    private String attendanceStatus(String status) {
        if (status == null || !List.of("PRESENT", "ABSENT", "LATE", "EXCUSED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_ATTENDANCE_STATUS");
        }
        return status;
    }

    private void notifyWorker(long workerId, String type, String relatedType,
                              long relatedId, String parameter, Object value) {
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json,related_type,"
                        + "related_id) VALUES(?,?,JSON_OBJECT(?,?),?,?)",
                workerId, type, parameter, value, relatedType, relatedId);
    }

    private void notifyWorker(long workerId, String type, String relatedType,
                              long relatedId, String firstKey, Object firstValue,
                              String secondKey, Object secondValue,
                              String thirdKey, Object thirdValue) {
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json,related_type,"
                        + "related_id) VALUES(?,?,JSON_OBJECT(?,?,?,?,?,?),?,?)",
                workerId, type, firstKey, firstValue, secondKey, secondValue,
                thirdKey, thirdValue, relatedType, relatedId);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private boolean exists(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count != null && count > 0;
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }

    public record AttendanceRequest(String date, String status, String remarks) { }
    public record AttendanceCorrectionRequest(String status, String remarks, String reason) { }
    public record ExtensionRequest(String newEndDate, String reason) { }
    public record BulkReleaseRequest(List<Long> assignmentIds, String releaseDate,
                                     String status, String reason) { }
    public record PerformanceRequest(int quality, int punctuality, int reliability,
                                     int teamwork, int conduct, int taskCompletion,
                                     String feedback) { }
    public record ReleaseRequest(String releaseDate, String status, String reason) { }
}
