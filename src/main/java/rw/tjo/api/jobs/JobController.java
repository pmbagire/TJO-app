package rw.tjo.api.jobs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import rw.tjo.api.web.ApiProblem;

import java.sql.Date;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
public class JobController {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public JobController(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @GetMapping("/jobs")
    public Map<String, Object> browseJobs(Authentication authentication) {
        List<Map<String, Object>> jobs = jdbc.query(
                jobSelect() + " WHERE j.status='PUBLISHED' "
                        + "AND j.application_deadline >= CURRENT_DATE ORDER BY j.created_at DESC",
                (rs, row) -> jobMap(rs));
        markHiredCompanies(jobs, authentication);
        return Map.of("data", Map.of("jobs", jobs));
    }

    @GetMapping("/jobs/{id}")
    public Map<String, Object> job(@PathVariable long id, Authentication authentication) {
        List<Map<String, Object>> results = jdbc.query(
                jobSelect() + " WHERE j.id=?", (rs, row) -> jobMap(rs), id);
        if (results.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        markHiredCompanies(results, authentication);
        return Map.of("data", results.get(0));
    }

    private void markHiredCompanies(List<Map<String, Object>> jobs,
                                    Authentication authentication) {
        boolean worker = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_WORKER".equals(authority.getAuthority()));
        Set<Long> activeCompanyIds = worker
                ? new HashSet<>(jdbc.queryForList(
                        "SELECT DISTINCT j.company_id FROM employment_assignments e "
                                + "JOIN jobs j ON j.id=e.job_id "
                                + "WHERE e.worker_id=? AND e.status='ACTIVE'",
                        Long.class, accountId(authentication)))
                : Set.of();
        for (int i = 0; i < jobs.size(); i++) {
            Map<String, Object> job = jobs.get(i);
            Map<String, Object> enriched = new LinkedHashMap<>(job);
            long companyId = ((Number) job.get("companyId")).longValue();
            enriched.put("hiredByWorker", activeCompanyIds.contains(companyId));
            jobs.set(i, enriched);
        }
    }

    @GetMapping("/hr/jobs/{jobId}/applications")
    public Map<String, Object> companyApplications(@PathVariable long jobId,
                                                     Authentication authentication) {
        long companyId = companyId(authentication);
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE id=? AND company_id=?",
                Integer.class, jobId, companyId);
        if (owned == null || owned == 0) {
            throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        }
        List<Map<String, Object>> applications = jdbc.query(
                "SELECT a.id,a.status,a.applied_at,w.account_id AS workerId,w.phone,w.gender_code,"
                        + "w.education_code,w.experience_months,w.skills_json,ac.username,"
                        + "reputation.averageRating,reputation.ratedAssignments,"
                        + "history.completedAssignments "
                        + "FROM applications a JOIN workers w ON w.account_id=a.worker_id "
                        + "JOIN accounts ac ON ac.id=w.account_id "
                        + "LEFT JOIN (SELECT e.worker_id,AVG(pe.overall_rating) AS averageRating,"
                        + "COUNT(DISTINCT e.id) AS ratedAssignments FROM employment_assignments e "
                        + "JOIN performance_evaluations pe ON pe.assignment_id=e.id "
                        + "WHERE e.status<>'ACTIVE' GROUP BY e.worker_id) reputation "
                        + "ON reputation.worker_id=w.account_id "
                        + "LEFT JOIN (SELECT worker_id,COUNT(*) AS completedAssignments "
                        + "FROM employment_assignments WHERE status<>'ACTIVE' "
                        + "GROUP BY worker_id) history ON history.worker_id=w.account_id "
                        + "WHERE a.job_id=? "
                        + "ORDER BY reputation.averageRating IS NULL, reputation.averageRating DESC,"
                        + "a.applied_at ASC",
                (rs, row) -> Map.ofEntries(
                        Map.entry("id", rs.getLong("id")),
                        Map.entry("workerId", rs.getLong("workerId")),
                        Map.entry("username", rs.getString("username") == null
                                ? "" : rs.getString("username")),
                        Map.entry("status", rs.getString("status")),
                        Map.entry("phone", rs.getString("phone")),
                        Map.entry("gender", rs.getString("gender_code") == null
                                ? "" : rs.getString("gender_code")),
                        Map.entry("education", rs.getString("education_code") == null
                                ? "NONE" : rs.getString("education_code")),
                        Map.entry("experienceMonths", rs.getObject("experience_months") == null
                                ? 0 : rs.getInt("experience_months")),
                        Map.entry("skills", rs.getString("skills_json") == null
                                ? "[]" : rs.getString("skills_json")),
                        Map.entry("averageRating", rs.getObject("averageRating") == null
                                ? "" : rs.getBigDecimal("averageRating")),
                        Map.entry("ratedAssignments", rs.getObject("ratedAssignments") == null
                                ? 0 : rs.getInt("ratedAssignments")),
                        Map.entry("completedAssignments", rs.getObject("completedAssignments") == null
                                ? 0 : rs.getInt("completedAssignments")),
                        Map.entry("appliedAt", rs.getTimestamp("applied_at").toInstant().toString())),
                jobId);
        return Map.of("data", Map.of("applications", applications));
    }

    @Transactional
    @PostMapping("/hr/applications/{applicationId}/status")
    public Map<String, Object> updateApplicationStatus(@PathVariable long applicationId,
                                                        @RequestBody ApplicationStatusRequest request,
                                                        Authentication authentication) {
        long companyId = companyId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT a.id,a.job_id,a.worker_id,a.status,j.title,j.start_date,j.expected_end_date "
                        + "FROM applications a JOIN jobs j ON j.id=a.job_id "
                        + "WHERE a.id=? AND j.company_id=?",
                (rs, row) -> Map.of("id", rs.getLong("id"), "jobId", rs.getLong("job_id"),
                        "workerId", rs.getLong("worker_id"), "status", rs.getString("status"),
                        "title", rs.getString("title"), "startDate", rs.getDate("start_date").toString(),
                        "endDate", rs.getDate("expected_end_date").toString()),
                applicationId, companyId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "APPLICATION_NOT_FOUND");
        Map<String, Object> application = rows.get(0);
        String status = request.status();
        if (!List.of("UNDER_REVIEW", "SHORTLISTED", "ACCEPTED", "REJECTED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_APPLICATION_STATUS");
        }
        String previous = (String) application.get("status");
        if (previous.equals(status)) {
            return Map.of("data", Map.of("id", applicationId, "status", status));
        }
        if ("ACCEPTED".equals(previous) || "REJECTED".equals(previous)) {
            throw problem(HttpStatus.CONFLICT, "APPLICATION_ALREADY_FINALIZED");
        }
        jdbc.update("UPDATE applications SET status=? WHERE id=?", status, applicationId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,changes_json) "
                        + "VALUES(?,?,?,?,?,JSON_OBJECT('previousStatus',?,'newStatus',?))",
                accountId(authentication), "APPLICATION", applicationId,
                "APPLICATION_STATUS_CHANGED", request.reason(), previous, status);
        if ("ACCEPTED".equals(status)) {
            Integer capacity = jdbc.queryForObject(
                    "SELECT workers_required FROM jobs WHERE id=? AND company_id=? FOR UPDATE",
                    Integer.class, application.get("jobId"), companyId);
            Long activeAssignments = count(
                    "SELECT COUNT(*) FROM employment_assignments WHERE job_id=? AND status='ACTIVE'",
                    application.get("jobId"));
            if (capacity == null || activeAssignments >= capacity) {
                throw problem(HttpStatus.CONFLICT, "JOB_CAPACITY_REACHED");
            }
            jdbc.update("INSERT IGNORE INTO employment_assignments"
                            + "(job_id,worker_id,start_date,original_end_date,current_end_date,status) "
                            + "VALUES(?,?,?,?,?,'ACTIVE')",
                    application.get("jobId"), application.get("workerId"),
                    Date.valueOf((String) application.get("startDate")),
                    Date.valueOf((String) application.get("endDate")),
                    Date.valueOf((String) application.get("endDate")));
        }
        String notificationType = "UNDER_REVIEW".equals(status) ? "APPLICATION_UNDER_REVIEW"
                : "SHORTLISTED".equals(status) ? "APPLICATION_SHORTLISTED"
                : "ACCEPTED".equals(status) ? "APPLICATION_ACCEPTED"
                : "APPLICATION_REJECTED";
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json,related_type,related_id) "
                        + "VALUES(?,?,JSON_OBJECT('jobTitle',?,'status',?,'reason',?),"
                        + "'APPLICATION',?)",
                application.get("workerId"), notificationType, application.get("title"), status,
                request.reason() == null ? "" : request.reason().trim(), applicationId);
        return Map.of("data", Map.of("id", applicationId, "status", status));
    }

    @GetMapping("/hr/jobs")
    public Map<String, Object> companyJobs(Authentication authentication) {
        long companyId = companyId(authentication);
        List<Map<String, Object>> jobs = jdbc.query(
                jobSelect() + " WHERE j.company_id=? ORDER BY j.created_at DESC",
                (rs, row) -> jobMap(rs), companyId);
        return Map.of("data", Map.of("jobs", jobs));
    }

    @Transactional
    @PostMapping("/hr/jobs")
    public Map<String, Object> createJob(@RequestBody JobRequest request,
                                         Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB");
        long accountId = accountId(authentication);
        long companyId = companyId(authentication);
        validateJob(request);
        LocalDate start = date(request.startDate());
        LocalDate end = date(request.endDate());
        LocalDate deadline = date(request.applicationDeadline());
        long sectorId = sectorId(request.province(), request.district(), request.sector());
        String status = request.status() == null ? "PUBLISHED" : request.status();
        if (!List.of("DRAFT", "PUBLISHED").contains(status)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB_STATUS");
        }
        if ("PUBLISHED".equals(status)) requireVerifiedCompany(companyId);
        String skillsJson = skillsJson(request);
        jdbc.update("INSERT INTO jobs(company_id,created_by,title,category_code,description_en,"
                        + "description_rw,workers_required,sector_id,education_code,experience_months,"
                        + "skills_json,disability_inclusion_code,duration_value,duration_unit,"
                        + "start_date,expected_end_date,application_deadline,salary_description,status) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                companyId, accountId, request.title().trim(), request.category(),
                request.description().trim(), request.descriptionRw(), request.workersRequired(),
                sectorId, request.education(), request.requiredExperienceMonths(), skillsJson,
                request.disabilityInclusion(), request.duration(), request.durationUnit(),
                Date.valueOf(start), Date.valueOf(end), Date.valueOf(deadline),
                request.salaryDescription(), status);
        long jobId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if ("PUBLISHED".equals(status)) notifyMatchingWorkers(jobId, sectorId, request.category());
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,"
                        + "changes_json) VALUES(?,?,?,?,JSON_OBJECT('status',?))",
                accountId, "JOB", jobId, "JOB_CREATED", status);
        return Map.of("data", Map.of("id", jobId, "status", status));
    }

    @Transactional
    @PutMapping("/hr/jobs/{jobId}")
    public Map<String, Object> editJob(@PathVariable long jobId,
                                       @RequestBody JobRequest request,
                                       Authentication authentication) {
        if (request == null) throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB");
        validateJob(request);
        long companyId = companyId(authentication);
        long actor = accountId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT status FROM jobs WHERE id=? AND company_id=? FOR UPDATE",
                (rs, row) -> Map.of("status", rs.getString("status")), jobId, companyId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        String status = (String) rows.get(0).get("status");
        if (!List.of("DRAFT", "CLOSED").contains(status)
                || exists("SELECT COUNT(*) FROM applications WHERE job_id=?", jobId)
                || exists("SELECT COUNT(*) FROM employment_assignments WHERE job_id=?", jobId)) {
            throw problem(HttpStatus.CONFLICT, "JOB_CANNOT_BE_EDITED");
        }
        LocalDate start = date(request.startDate());
        LocalDate end = date(request.endDate());
        LocalDate deadline = date(request.applicationDeadline());
        long sectorId = sectorId(request.province(), request.district(), request.sector());
        jdbc.update("UPDATE jobs SET title=?,category_code=?,description_en=?,description_rw=?,"
                        + "workers_required=?,sector_id=?,education_code=?,experience_months=?,"
                        + "skills_json=?,disability_inclusion_code=?,duration_value=?,duration_unit=?,"
                        + "start_date=?,expected_end_date=?,application_deadline=?,salary_description=? "
                        + "WHERE id=? AND company_id=?",
                request.title().trim(), request.category(), request.description().trim(),
                request.descriptionRw(), request.workersRequired(), sectorId, request.education(),
                request.requiredExperienceMonths(), skillsJson(request),
                request.disabilityInclusion(), request.duration(), request.durationUnit(),
                Date.valueOf(start), Date.valueOf(end), Date.valueOf(deadline),
                request.salaryDescription(), jobId, companyId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,"
                        + "changes_json) VALUES(?,?,?,?,JSON_OBJECT('status',?,'title',?))",
                actor, "JOB", jobId, "JOB_EDITED", status, request.title().trim());
        return Map.of("data", Map.of("id", jobId, "status", status));
    }

    @Transactional
    @PostMapping("/hr/jobs/{jobId}/status")
    public Map<String, Object> updateJobStatus(@PathVariable long jobId,
                                               @RequestBody JobStatusRequest request,
                                               Authentication authentication) {
        if (request == null || request.status() == null
                || !List.of("PUBLISHED", "CLOSED", "CANCELLED").contains(request.status())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB_STATUS");
        }
        long companyId = companyId(authentication);
        if ("PUBLISHED".equals(request.status())) requireVerifiedCompany(companyId);
        long accountId = accountId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT status,sector_id,category_code FROM jobs "
                        + "WHERE id=? AND company_id=? FOR UPDATE",
                (rs, row) -> Map.of("status", rs.getString("status"),
                        "sectorId", rs.getLong("sector_id"),
                        "category", rs.getString("category_code")), jobId, companyId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        Map<String, Object> job = rows.get(0);
        String previous = (String) job.get("status");
        String next = request.status();
        if (previous.equals(next)) return Map.of("data", Map.of("status", next));
        if (!List.of("DRAFT", "PUBLISHED", "CLOSED").contains(previous)
                || ("DRAFT".equals(previous) && !"PUBLISHED".equals(next))) {
            throw problem(HttpStatus.CONFLICT, "INVALID_JOB_STATUS_TRANSITION");
        }
        if ("CANCELLED".equals(next)
                && (request.reason() == null || request.reason().isBlank())) {
            throw problem(HttpStatus.BAD_REQUEST, "CANCELLATION_REASON_REQUIRED");
        }
        jdbc.update("UPDATE jobs SET status=? WHERE id=? AND company_id=?",
                next, jobId, companyId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason,"
                        + "changes_json) VALUES(?,?,?,?,?,JSON_OBJECT('previousStatus',?,"
                        + "'newStatus',?))",
                accountId, "JOB", jobId, "JOB_STATUS_CHANGED", request.reason(),
                previous, next);
        if ("PUBLISHED".equals(next)) {
            notifyMatchingWorkers(jobId, (long) job.get("sectorId"),
                    (String) job.get("category"));
        }
        return Map.of("data", Map.of("status", next));
    }

    @Transactional
    @PostMapping("/jobs/{jobId}/applications")
    public Map<String, Object> apply(@PathVariable long jobId, Authentication authentication) {
        long workerId = accountId(authentication);
        Map<String, Object> job = jdbc.query(
                "SELECT id,company_id FROM jobs WHERE id=? AND status='PUBLISHED' "
                        + "AND application_deadline>=CURRENT_DATE",
                (rs, row) -> Map.<String, Object>of("id", rs.getLong("id"), "companyId",
                        rs.getLong("company_id")), jobId).stream().findFirst()
                .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "JOB_NOT_OPEN"));
        if (exists("SELECT COUNT(*) FROM applications WHERE job_id=? AND worker_id=?",
                jobId, workerId)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_APPLICATION");
        }
        jdbc.update("INSERT INTO applications(job_id,worker_id,status) VALUES(?,?,'SUBMITTED')",
                jobId, workerId);
        long applicationId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'APPLICATION', ?, 'APPLICATION_SUBMITTED')",
                workerId, applicationId);
        Long hrId = jdbc.queryForObject(
                "SELECT account_id FROM hr_accounts WHERE company_id=? ORDER BY account_id LIMIT 1",
                Long.class, job.get("companyId"));
        if (hrId != null) {
            jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json,"
                            + "related_type,related_id) VALUES(?,?,JSON_OBJECT('jobId',?),?,?)",
                    hrId, "NEW_APPLICATION", Long.toString(jobId), "JOB", jobId);
        }
        return Map.of("data", Map.of("id", applicationId, "status", "SUBMITTED"));
    }

    @GetMapping("/worker/applications")
    public Map<String, Object> workerApplications(Authentication authentication) {
        long workerId = accountId(authentication);
        List<Map<String, Object>> applications = jdbc.query(
                "SELECT a.id,j.id AS jobId,j.title AS jobTitle,c.name AS companyName,"
                        + "a.status,a.applied_at AS appliedAt FROM applications a "
                        + "JOIN jobs j ON j.id=a.job_id JOIN companies c ON c.id=j.company_id "
                        + "WHERE a.worker_id=? ORDER BY a.applied_at DESC",
                (rs, row) -> Map.of("id", rs.getLong("id"), "jobId", rs.getLong("jobId"),
                        "jobTitle", rs.getString("jobTitle"),
                        "companyName", rs.getString("companyName"),
                        "status", rs.getString("status"),
                        "appliedAt", rs.getTimestamp("appliedAt").toInstant().toString()),
                workerId);
        return Map.of("data", Map.of("applications", applications));
    }

    @GetMapping("/worker/dashboard")
    public Map<String, Object> workerDashboard(Authentication authentication) {
        long workerId = accountId(authentication);
        Long applications = count("SELECT COUNT(*) FROM applications WHERE worker_id=?", workerId);
        Long pending = count("SELECT COUNT(*) FROM applications WHERE worker_id=? "
                + "AND status IN ('SUBMITTED','UNDER_REVIEW')", workerId);
        Long employment = count("SELECT COUNT(*) FROM employment_assignments WHERE worker_id=? "
                + "AND status='ACTIVE'", workerId);
        Long completedAssignments = count("SELECT COUNT(*) FROM employment_assignments "
                + "WHERE worker_id=? AND status<>'ACTIVE'", workerId);
        Double averageRating = jdbc.queryForObject("SELECT AVG(pe.overall_rating) "
                + "FROM performance_evaluations pe JOIN employment_assignments e "
                + "ON e.id=pe.assignment_id WHERE e.worker_id=?", Double.class, workerId);
        Long unread = count("SELECT COUNT(*) FROM notifications WHERE account_id=? AND read_at IS NULL",
                workerId);
        Long available = count("SELECT COUNT(*) FROM jobs j JOIN workers w "
                        + "ON w.account_id=? WHERE j.status='PUBLISHED' "
                        + "AND j.application_deadline>=CURRENT_DATE AND j.sector_id=w.sector_id "
                        + "AND (j.education_code='NONE' OR (w.education_code IS NOT NULL "
                        + "AND FIELD(w.education_code,'NONE','PRIMARY','LOWER_SECONDARY',"
                        + "'UPPER_SECONDARY_TVET','DIPLOMA','BACHELORS','MASTERS_OR_HIGHER') "
                        + ">= FIELD(j.education_code,'NONE','PRIMARY','LOWER_SECONDARY',"
                        + "'UPPER_SECONDARY_TVET','DIPLOMA','BACHELORS','MASTERS_OR_HIGHER')))",
                workerId);

        Long totalScheduled = count(
                "SELECT COUNT(*) FROM attendance_records ar JOIN employment_assignments e "
                        + "ON e.id=ar.assignment_id WHERE e.worker_id=?", workerId);
        Long totalPresent = count(
                "SELECT COUNT(*) FROM attendance_records ar JOIN employment_assignments e "
                        + "ON e.id=ar.assignment_id WHERE e.worker_id=? AND ar.status IN ('PRESENT','LATE')", workerId);
        int reliabilityPct = totalScheduled > 0 ? (int) Math.round((totalPresent * 100.0) / totalScheduled) : 100;

        List<Map<String, Object>> workerRows = jdbc.query(
                "SELECT ac.username, w.phone, w.gender_code AS gender, w.education_code AS education, "
                        + "w.experience_months AS experienceMonths, w.skills_json AS skills, "
                        + "p.name AS province, d.name AS district, s.name AS sector "
                        + "FROM workers w JOIN accounts ac ON ac.id=w.account_id "
                        + "JOIN sectors s ON s.id=w.sector_id JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id WHERE w.account_id=?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("username", rs.getString("username") == null ? "" : rs.getString("username")),
                        Map.entry("phone", rs.getString("phone") == null ? "" : rs.getString("phone")),
                        Map.entry("gender", rs.getString("gender") == null ? "" : rs.getString("gender")),
                        Map.entry("education", rs.getString("education") == null ? "NONE" : rs.getString("education")),
                        Map.entry("experienceMonths", rs.getObject("experienceMonths") == null ? 0 : rs.getInt("experienceMonths")),
                        Map.entry("skills", rs.getString("skills") == null ? "[]" : rs.getString("skills")),
                        Map.entry("province", rs.getString("province")),
                        Map.entry("district", rs.getString("district")),
                        Map.entry("sector", rs.getString("sector"))
                ),
                workerId);
        Map<String, Object> workerInfo = workerRows.isEmpty() ? Map.of() : workerRows.get(0);

        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("applications", applications);
        response.put("pendingApplications", pending);
        response.put("activeAssignments", employment);
        response.put("unreadNotifications", unread);
        response.put("availableJobs", available);
        response.put("completedAssignments", completedAssignments);
        response.put("averageRating", averageRating == null ? "" : averageRating);
        response.put("totalScheduledDays", totalScheduled);
        response.put("totalPresentDays", totalPresent);
        response.put("attendanceReliability", reliabilityPct);
        response.put("username", workerInfo.getOrDefault("username", ""));
        response.put("province", workerInfo.getOrDefault("province", ""));
        response.put("district", workerInfo.getOrDefault("district", ""));
        response.put("sector", workerInfo.getOrDefault("sector", ""));
        response.put("education", workerInfo.getOrDefault("education", "NONE"));
        response.put("experienceMonths", workerInfo.getOrDefault("experienceMonths", 0));
        response.put("skills", workerInfo.getOrDefault("skills", "[]"));
        return Map.of("data", response);
    }

    @GetMapping("/hr/dashboard")
    public Map<String, Object> hrDashboard(Authentication authentication) {
        long companyId = companyId(authentication);
        long accountId = accountId(authentication);
        Long jobs = count("SELECT COUNT(*) FROM jobs WHERE company_id=? AND status='PUBLISHED'",
                companyId);
        Long vacancies = count("SELECT COUNT(*) FROM jobs j "
                        + "WHERE j.company_id=? AND j.status='PUBLISHED' "
                        + "AND j.workers_required>(SELECT COUNT(*) FROM employment_assignments e "
                        + "WHERE e.job_id=j.id AND e.status='ACTIVE')", companyId);
        Long awaiting = count("SELECT COUNT(*) FROM applications a JOIN jobs j ON j.id=a.job_id "
                + "WHERE j.company_id=? AND a.status IN ('SUBMITTED','UNDER_REVIEW')", companyId);
        Long hired = count("SELECT COUNT(*) FROM employment_assignments e JOIN jobs j "
                + "ON j.id=e.job_id WHERE j.company_id=? AND e.status='ACTIVE'", companyId);
        Long expiredJobs = count("SELECT COUNT(*) FROM jobs WHERE company_id=? "
                + "AND status='PUBLISHED' AND application_deadline<CURRENT_DATE", companyId);
        Long applications = count("SELECT COUNT(*) FROM applications a JOIN jobs j "
                + "ON j.id=a.job_id WHERE j.company_id=?", companyId);
        Long nearingCompletion = count("SELECT COUNT(*) FROM employment_assignments e "
                + "JOIN jobs j ON j.id=e.job_id WHERE j.company_id=? AND e.status='ACTIVE' "
                + "AND e.current_end_date BETWEEN CURRENT_DATE AND DATE_ADD(CURRENT_DATE,INTERVAL 7 DAY)",
                companyId);
        Long expiredAssignments = count("SELECT COUNT(*) FROM employment_assignments e "
                + "JOIN jobs j ON j.id=e.job_id WHERE j.company_id=? AND e.status='ACTIVE' "
                + "AND e.current_end_date<CURRENT_DATE", companyId);
        Long unread = count("SELECT COUNT(*) FROM notifications n JOIN hr_accounts h "
                + "ON h.account_id=n.account_id WHERE h.company_id=? AND n.read_at IS NULL",
                companyId);

        List<Map<String, Object>> companyRows = jdbc.query(
                "SELECT c.id, c.name, c.description, c.verification_status, ac.email AS hrEmail, "
                        + "p.name AS province, d.name AS district, s.name AS sector "
                        + "FROM companies c JOIN hr_accounts ha ON ha.company_id=c.id "
                        + "JOIN accounts ac ON ac.id=ha.account_id "
                        + "JOIN sectors s ON s.id=c.sector_id JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id WHERE ha.account_id=?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("companyName", rs.getString("name") == null ? "" : rs.getString("name")),
                        Map.entry("description", rs.getString("description") == null ? "" : rs.getString("description")),
                        Map.entry("verificationStatus", rs.getString("verification_status") == null ? "UNVERIFIED" : rs.getString("verification_status")),
                        Map.entry("hrEmail", rs.getString("hrEmail") == null ? "" : rs.getString("hrEmail")),
                        Map.entry("province", rs.getString("province")),
                        Map.entry("district", rs.getString("district")),
                        Map.entry("sector", rs.getString("sector"))
                ),
                accountId);
        Map<String, Object> companyInfo = companyRows.isEmpty() ? Map.of() : companyRows.get(0);

        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("publishedJobs", jobs);
        response.put("openVacancies", vacancies);
        response.put("awaitingReview", awaiting);
        response.put("hiredWorkers", hired);
        response.put("expiredJobs", expiredJobs);
        response.put("applications", applications);
        response.put("nearingCompletion", nearingCompletion);
        response.put("expiredAssignments", expiredAssignments);
        response.put("unreadNotifications", unread);
        response.put("companyName", companyInfo.getOrDefault("companyName", ""));
        response.put("hrEmail", companyInfo.getOrDefault("hrEmail", ""));
        response.put("verificationStatus", companyInfo.getOrDefault("verificationStatus", "UNVERIFIED"));
        response.put("description", companyInfo.getOrDefault("description", ""));
        response.put("province", companyInfo.getOrDefault("province", ""));
        response.put("district", companyInfo.getOrDefault("district", ""));
        response.put("sector", companyInfo.getOrDefault("sector", ""));
        return Map.of("data", response);
    }

    @GetMapping("/worker/profile")
    public Map<String, Object> workerProfile(Authentication authentication) {
        long workerId = accountId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT ac.username, w.phone, w.gender_code AS gender, w.education_code AS education, "
                        + "w.experience_months AS experienceMonths, w.skills_json AS skills, "
                        + "p.name AS province, d.name AS district, s.name AS sector "
                        + "FROM workers w JOIN accounts ac ON ac.id=w.account_id "
                        + "JOIN sectors s ON s.id=w.sector_id JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id WHERE w.account_id=?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("username", rs.getString("username") == null ? "" : rs.getString("username")),
                        Map.entry("phone", rs.getString("phone") == null ? "" : rs.getString("phone")),
                        Map.entry("gender", rs.getString("gender") == null ? "" : rs.getString("gender")),
                        Map.entry("education", rs.getString("education") == null ? "NONE" : rs.getString("education")),
                        Map.entry("experienceMonths", rs.getObject("experienceMonths") == null ? 0 : rs.getInt("experienceMonths")),
                        Map.entry("skills", rs.getString("skills") == null ? "[]" : rs.getString("skills")),
                        Map.entry("province", rs.getString("province")),
                        Map.entry("district", rs.getString("district")),
                        Map.entry("sector", rs.getString("sector"))
                ),
                workerId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "WORKER_NOT_FOUND");
        return Map.of("data", rows.get(0));
    }

    @GetMapping("/hr/company/profile")
    public Map<String, Object> hrCompanyProfile(Authentication authentication) {
        long accountId = accountId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT c.name,c.description,c.verification_status AS verificationStatus,"
                        + "c.verification_reason AS verificationReason,"
                        + "(SELECT ap.status FROM company_appeals ap WHERE ap.company_id=c.id "
                        + "ORDER BY ap.created_at DESC,ap.id DESC LIMIT 1) AS appealStatus,"
                        + "ac.email, p.name AS province, d.name AS district, s.name AS sector "
                        + "FROM companies c JOIN hr_accounts ha ON ha.company_id=c.id "
                        + "JOIN accounts ac ON ac.id=ha.account_id "
                        + "JOIN sectors s ON s.id=c.sector_id JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id WHERE ha.account_id=?",
                (rs, row) -> Map.<String, Object>ofEntries(
                        Map.entry("name", rs.getString("name") == null ? "" : rs.getString("name")),
                        Map.entry("email", rs.getString("email") == null ? "" : rs.getString("email")),
                        Map.entry("description", rs.getString("description") == null ? "" : rs.getString("description")),
                        Map.entry("verificationStatus", rs.getString("verificationStatus") == null ? "UNVERIFIED" : rs.getString("verificationStatus")),
                        Map.entry("verificationReason", rs.getString("verificationReason") == null ? "" : rs.getString("verificationReason")),
                        Map.entry("appealStatus", rs.getString("appealStatus") == null ? "" : rs.getString("appealStatus")),
                        Map.entry("province", rs.getString("province")),
                        Map.entry("district", rs.getString("district")),
                        Map.entry("sector", rs.getString("sector"))
                ),
                accountId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND");
        return Map.of("data", rows.get(0));
    }

    @Transactional
    @PostMapping("/worker/profile")
    public Map<String, Object> updateWorkerProfile(@RequestBody WorkerProfileRequest request,
                                                    Authentication authentication) {
        long workerId = accountId(authentication);
        if (request == null) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PROFILE");
        }
        String username = request.username() == null ? null : request.username().trim();
        if (username != null && (username.isEmpty() || username.length() > 80)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PROFILE");
        }
        if (request.phone() != null && !request.phone().matches("07\\d{8}")) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PROFILE");
        }
        boolean hasLocation = request.province() != null || request.district() != null
                || request.sector() != null;
        Long sector = null;
        if (hasLocation) {
            if (request.province() == null || request.province().isBlank()
                    || request.district() == null || request.district().isBlank()
                    || request.sector() == null || request.sector().isBlank()) {
                throw problem(HttpStatus.BAD_REQUEST, "INVALID_PROFILE");
            }
            sector = sectorId(request.province(), request.district(), request.sector());
        }
        Integer experience = request.experienceMonths() == null
                || request.experienceMonths().isBlank() ? null
                : parseNonNegative(request.experienceMonths(), "INVALID_EXPERIENCE");
        String education = request.educationLevel() == null ? null
                : "0".equals(request.educationLevel()) ? null : request.educationLevel();
        String skills = request.skills() == null ? null
                : request.skills().isBlank() ? "[]"
                : objectMapper.valueToTree(request.skills().split(",")).toString();
        if (username == null && request.phone() == null && !hasLocation
                && request.experienceMonths() == null && request.educationLevel() == null
                && skills == null) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_PROFILE");
        }
        if (!exists("SELECT COUNT(*) FROM workers WHERE account_id=?", workerId)) {
            throw problem(HttpStatus.NOT_FOUND, "WORKER_NOT_FOUND");
        }
        if (username != null) {
            if (exists("SELECT COUNT(*) FROM accounts WHERE username=? AND id<>?",
                    username, workerId)) {
                throw problem(HttpStatus.CONFLICT, "DUPLICATE_USERNAME");
            }
            jdbc.update("UPDATE accounts SET username=? WHERE id=?", username, workerId);
        }
        List<String> assignments = new java.util.ArrayList<>();
        List<Object> values = new java.util.ArrayList<>();
        if (request.phone() != null) {
            assignments.add("phone=?");
            values.add(request.phone());
        }
        if (sector != null) {
            assignments.add("sector_id=?");
            values.add(sector);
        }
        if (request.educationLevel() != null) {
            assignments.add("education_code=?");
            values.add(education);
        }
        if (request.experienceMonths() != null && !request.experienceMonths().isBlank()) {
            assignments.add("experience_months=?");
            values.add(experience);
        }
        if (request.skills() != null) {
            assignments.add("skills_json=?");
            values.add(skills);
        }
        if (!assignments.isEmpty()) {
            values.add(workerId);
            jdbc.update("UPDATE workers SET " + String.join(",", assignments)
                    + " WHERE account_id=?", values.toArray());
        }
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'WORKER', ?, 'WORKER_PROFILE_UPDATED')",
                workerId, workerId);
        return Map.of("data", Map.of("status", "UPDATED"));
    }

    @Transactional
    @PutMapping("/hr/company/profile")
    public Map<String, Object> updateCompanyProfile(@RequestBody CompanyProfileRequest request,
                                                    Authentication authentication) {
        if (request == null || request.name() == null || request.name().trim().isEmpty()
                || request.name().trim().length() > 180
                || request.email() == null || !request.email().contains("@")
                || request.description() == null || request.description().trim().length() > 1000) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_COMPANY_PROFILE");
        }
        long accountId = accountId(authentication);
        long companyId = companyId(authentication);
        String email = request.email().trim().toLowerCase();
        if (exists("SELECT COUNT(*) FROM accounts WHERE email=? AND id<>?", email, accountId)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_EMAIL");
        }
        long sector = sectorId(request.province(), request.district(), request.sector());
        jdbc.update("UPDATE companies SET name=?,description=?,sector_id=? WHERE id=?",
                request.name().trim(), request.description().trim(), sector, companyId);
        jdbc.update("UPDATE accounts SET email=? WHERE id=?", email, accountId);
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code) "
                        + "VALUES(?, 'COMPANY', ?, 'COMPANY_PROFILE_UPDATED')",
                accountId, companyId);
        return Map.of("data", Map.of("status", "UPDATED"));
    }

    @PostMapping("/worker/language")
    public Map<String, Object> updateWorkerLanguage(@RequestBody WorkerLanguageRequest request,
                                                     Authentication authentication) {
        if (!"en".equals(request.preferredLanguage())
                && !"rw".equals(request.preferredLanguage())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_LANGUAGE");
        }
        jdbc.update("UPDATE accounts SET preferred_language=? WHERE id=? AND role='WORKER'",
                request.preferredLanguage(), accountId(authentication));
        return Map.of("data", Map.of("status", "UPDATED"));
    }

    @Transactional
    @PostMapping("/jobs/{jobId}/reports")
    public Map<String, Object> reportJob(@PathVariable long jobId,
                                         @RequestBody JobReportRequest request,
                                         Authentication authentication) {
        long workerId = accountId(authentication);
        if (!exists("SELECT COUNT(*) FROM jobs WHERE id=?", jobId)) {
            throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        }
        if (request.reasonCode() == null || request.reasonCode().isBlank()) {
            throw problem(HttpStatus.BAD_REQUEST, "REPORT_REASON_REQUIRED");
        }
        if (exists("SELECT COUNT(*) FROM job_reports WHERE job_id=? AND worker_id=?",
                jobId, workerId)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_REPORT");
        }
        jdbc.update("INSERT INTO job_reports(job_id,worker_id,reason_code,details) VALUES(?,?,?,?)",
                jobId, workerId, request.reasonCode(), request.details());
        jdbc.update("INSERT INTO audit_logs(account_id,entity_type,entity_id,action_code,reason) "
                        + "VALUES(?, 'JOB', ?, 'JOB_REPORTED', ?)",
                workerId, jobId, request.reasonCode());
        return Map.of("data", Map.of("status", "RECEIVED"));
    }

    @Transactional
    @PostMapping("/jobs/{jobId}/company-reports")
    public Map<String, Object> reportCompany(@PathVariable long jobId,
                                             @RequestBody CompanyReportRequest request,
                                             Authentication authentication) {
        long workerId = accountId(authentication);
        if (request == null || request.reasonCode() == null
                || !List.of("FAKE_COMPANY", "REQUESTS_FEE", "UNSAFE_WORK",
                        "DISCRIMINATION", "OTHER").contains(request.reasonCode())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_COMPANY_REPORT");
        }
        String details = request.details() == null ? "" : request.details().trim();
        if (details.length() > 1000) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_COMPANY_REPORT");
        }
        Long companyId;
        try {
            companyId = jdbc.queryForObject(
                    "SELECT company_id FROM jobs WHERE id=?", Long.class, jobId);
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        }
        if (companyId == null) throw problem(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND");
        if (exists("SELECT COUNT(*) FROM company_reports "
                + "WHERE company_id=? AND worker_id=?", companyId, workerId)) {
            throw problem(HttpStatus.CONFLICT, "DUPLICATE_COMPANY_REPORT");
        }
        jdbc.update("INSERT INTO company_reports(company_id,job_id,worker_id,reason_code,details) "
                        + "VALUES(?,?,?,?,?)",
                companyId, jobId, workerId, request.reasonCode(), details);
        return Map.of("data", Map.of("status", "RECEIVED"));
    }

    @GetMapping("/notifications")
    public Map<String, Object> notifications(Authentication authentication) {
        long accountId = accountId(authentication);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT id,type_code,parameters_json,related_type,related_id,read_at,created_at "
                        + "FROM notifications WHERE account_id=? ORDER BY created_at DESC LIMIT 100",
                (rs, row) -> Map.of("id", rs.getLong("id"),
                        "type", rs.getString("type_code"),
                        "parameters", rs.getString("parameters_json"),
                        "relatedType", rs.getString("related_type") == null
                                ? "" : rs.getString("related_type"),
                        "relatedId", rs.getObject("related_id") == null
                                ? "" : rs.getLong("related_id"),
                        "readAt", rs.getTimestamp("read_at") == null
                                ? "" : rs.getTimestamp("read_at").toInstant().toString(),
                        "createdAt", rs.getTimestamp("created_at").toInstant().toString()),
                accountId);
        return Map.of("data", Map.of("notifications", rows));
    }

    @PostMapping("/notifications/{notificationId}/read")
    public Map<String, Object> markNotificationRead(@PathVariable long notificationId,
                                                     Authentication authentication) {
        int changed = jdbc.update("UPDATE notifications SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP) "
                        + "WHERE id=? AND account_id=?",
                notificationId, accountId(authentication));
        if (changed == 0) throw problem(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND");
        return Map.of("data", Map.of("status", "READ"));
    }

    private void notifyMatchingWorkers(long jobId, long sectorId, String category) {
        jdbc.update("INSERT INTO notifications(account_id,type_code,parameters_json,related_type,related_id) "
                        + "SELECT w.account_id,'NEW_RELEVANT_JOB',"
                        + "JSON_OBJECT('jobId',?,'category',?), 'JOB',? FROM workers w "
                        + "JOIN accounts a ON a.id=w.account_id WHERE a.active=TRUE "
                        + "AND w.sector_id=? AND NOT EXISTS (SELECT 1 FROM notifications n "
                        + "WHERE n.account_id=w.account_id AND n.type_code='NEW_RELEVANT_JOB' "
                        + "AND n.related_type='JOB' AND n.related_id=?)",
                Long.toString(jobId), category, jobId, sectorId, jobId);
    }

    private String jobSelect() {
        return "SELECT j.id,j.title,j.category_code AS category,j.description_en AS description,"
                + "j.description_rw AS descriptionRw,j.workers_required AS workersRequired,"
                + "j.education_code AS education,j.experience_months AS experienceMonths,"
                + "j.skills_json AS requiredSkills,j.disability_inclusion_code AS disabilityInclusion,"
                + "j.duration_value AS duration,j.duration_unit AS durationUnit,"
                + "j.start_date AS startDate,j.expected_end_date AS endDate,"
                + "j.application_deadline AS applicationDeadline,j.status,"
                + "j.salary_description AS salaryDescription,"
                + "c.id AS companyId,c.name AS companyName,"
                + "c.verification_status AS verificationStatus,"
                + "p.name AS province,d.name AS district,s.name AS sector "
                + "FROM jobs j JOIN companies c ON c.id=j.company_id "
                + "JOIN sectors s ON s.id=j.sector_id JOIN districts d ON d.id=s.district_id "
                + "JOIN provinces p ON p.id=d.province_id";
    }

    private Map<String, Object> jobMap(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Map.ofEntries(Map.entry("id", rs.getLong("id")),
                Map.entry("title", rs.getString("title")),
                Map.entry("category", rs.getString("category")),
                Map.entry("description", rs.getString("description") == null ? "" : rs.getString("description")),
                Map.entry("descriptionRw", rs.getString("descriptionRw") == null ? "" : rs.getString("descriptionRw")),
                Map.entry("workersRequired", rs.getInt("workersRequired")),
                Map.entry("education", rs.getString("education")),
                Map.entry("experienceMonths", rs.getInt("experienceMonths")),
                Map.entry("requiredSkills", rs.getString("requiredSkills") == null
                        ? "" : rs.getString("requiredSkills")),
                Map.entry("disabilityInclusion", rs.getString("disabilityInclusion") == null
                        ? "" : rs.getString("disabilityInclusion")),
                Map.entry("duration", rs.getInt("duration")),
                Map.entry("durationUnit", rs.getString("durationUnit")),
                Map.entry("startDate", rs.getDate("startDate").toString()),
                Map.entry("endDate", rs.getDate("endDate").toString()),
                Map.entry("applicationDeadline", rs.getDate("applicationDeadline").toString()),
                Map.entry("status", rs.getString("status")),
                Map.entry("salaryDescription", rs.getString("salaryDescription") == null
                        ? "" : rs.getString("salaryDescription")),
                Map.entry("companyName", rs.getString("companyName")),
                Map.entry("companyId", rs.getLong("companyId")),
                Map.entry("verificationStatus", rs.getString("verificationStatus")),
                Map.entry("province", rs.getString("province")),
                Map.entry("district", rs.getString("district")),
                Map.entry("sector", rs.getString("sector")));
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

    private void requireVerifiedCompany(long companyId) {
        String status = jdbc.queryForObject(
                "SELECT verification_status FROM companies WHERE id=?", String.class, companyId);
        if (!"VERIFIED".equals(status)) {
            throw problem(HttpStatus.FORBIDDEN, "COMPANY_NOT_VERIFIED");
        }
    }

    private long sectorId(String province, String district, String sector) {
        List<Long> ids = jdbc.query(
                "SELECT s.id FROM sectors s JOIN districts d ON d.id=s.district_id "
                        + "JOIN provinces p ON p.id=d.province_id "
                        + "WHERE p.name=? AND d.name=? AND s.name=?",
                (rs, row) -> rs.getLong(1), province, district, sector);
        if (ids.size() != 1) throw problem(HttpStatus.BAD_REQUEST, "INVALID_LOCATION");
        return ids.get(0);
    }

    private LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (Exception exception) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_DATE");
        }
    }

    private int parseNonNegative(String value, String code) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw problem(HttpStatus.BAD_REQUEST, code);
        }
    }

    private void validateJob(JobRequest request) {
        if (request.title() == null || request.title().isBlank()
                || request.title().length() > 180
                || request.description() == null || request.description().isBlank()
                || request.workersRequired() < 1 || request.duration() < 1
                || request.requiredExperienceMonths() < 0
                || request.category() == null
                || !List.of("CONSTRUCTION", "DOMESTIC_WORK", "CLEANING", "SECURITY",
                        "PORTER_PACKING", "AGRICULTURE", "HOSPITALITY", "LOGISTICS", "OTHER")
                        .contains(request.category())
                || request.education() == null
                || !List.of("NONE", "PRIMARY", "LOWER_SECONDARY", "UPPER_SECONDARY_TVET",
                        "DIPLOMA", "BACHELORS", "MASTERS_OR_HIGHER").contains(request.education())
                || request.durationUnit() == null
                || !List.of("WEEKS", "MONTHS").contains(request.durationUnit())
                || request.disabilityInclusion() == null
                || !List.of("OPEN", "DISCUSS_ACCOMMODATIONS", "NOT_SUITABLE")
                        .contains(request.disabilityInclusion())) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB");
        }
        LocalDate start = date(request.startDate());
        LocalDate end = date(request.endDate());
        LocalDate deadline = date(request.applicationDeadline());
        if (!end.isAfter(start) || deadline.isAfter(start)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_JOB_DATES");
        }
    }

    private String skillsJson(JobRequest request) {
        return request.requiredSkills() == null || request.requiredSkills().isBlank()
                ? "[]" : objectMapper.valueToTree(request.requiredSkills().split(","))
                .toString();
    }

    private Long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private boolean exists(String sql, Object... args) {
        return count(sql, args) > 0;
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }

    public record JobRequest(String title, String category, String description,
                             String descriptionRw, int workersRequired, String province,
                             String district, String sector, String education,
                             int requiredExperienceMonths, String requiredSkills,
                             String disabilityInclusion, int duration, String durationUnit,
                             String startDate, String endDate, String applicationDeadline,
                             String salaryDescription, String status) { }
    public record WorkerProfileRequest(String username, String phone, String province,
                                       String district, String sector,
                                       String experienceMonths, String educationLevel,
                                       String skills) { }
    public record CompanyProfileRequest(String name, String email, String description,
                                       String province, String district, String sector) { }
    public record WorkerLanguageRequest(String preferredLanguage) { }
    public record JobReportRequest(String reasonCode, String details) { }
    public record CompanyReportRequest(String reasonCode, String details) { }
    public record ApplicationStatusRequest(String status, String reason) { }
    public record JobStatusRequest(String status, String reason) { }
}
