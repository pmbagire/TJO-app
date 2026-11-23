package rw.tjo.api.jobs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import rw.tjo.api.web.ApiProblem;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobControllerTest {
    @Test
    void workerCanReportACompanyWithAReasonAndOptionalDetails() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(21L))).thenReturn(7L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(7L), eq(10L)))
                .thenReturn(0L);
        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken worker =
                new UsernamePasswordAuthenticationToken("10", "worker");

        Map<String, Object> response = controller.reportCompany(21L,
                new JobController.CompanyReportRequest("REQUESTS_FEE",
                        "Asked me to pay before hiring"), worker);

        assertEquals("RECEIVED", ((Map<?, ?>) response.get("data")).get("status"));
        verify(jdbc).update("INSERT INTO company_reports"
                        + "(company_id,job_id,worker_id,reason_code,details) VALUES(?,?,?,?,?)",
                7L, 21L, 10L, "REQUESTS_FEE", "Asked me to pay before hiring");
    }

    @Test
    void companyReportRejectsUnknownReasonWithoutDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken worker =
                new UsernamePasswordAuthenticationToken("10", "worker");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.reportCompany(
                21L, new JobController.CompanyReportRequest("MADE_UP", ""), worker));

        assertEquals("INVALID_COMPANY_REPORT", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void workerProfileUpdateCanChangeOnlyPhone() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(10L))).thenReturn(1L);
        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken worker =
                new UsernamePasswordAuthenticationToken("10", "worker");

        controller.updateWorkerProfile(new JobController.WorkerProfileRequest(
                null, "0788123456", null, null, null, null, null, null), worker);

        verify(jdbc).update("UPDATE workers SET phone=? WHERE account_id=?",
                "0788123456", 10L);
        verify(jdbc, never()).update(eq("UPDATE accounts SET username=? WHERE id=?"),
                any(Object[].class));
    }

    @Test
    void workerProfileUpdateRejectsIncompleteLocationWithoutChangingAnything() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken worker =
                new UsernamePasswordAuthenticationToken("10", "worker");

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> controller.updateWorkerProfile(new JobController.WorkerProfileRequest(
                        null, null, "Kigali City", null, null, null, null, null), worker));

        assertEquals("INVALID_PROFILE", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void jobCreationRejectsMissingStructuredFieldsBeforeDatabaseWrites() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(5L))).thenReturn(2L);
        JobController controller = new JobController(jdbc, new ObjectMapper());
        JobController.JobRequest request = new JobController.JobRequest(
                "Seasonal work", null, "Temporary work", "", 2,
                "Province", "District", "Sector", "NONE", 0, "",
                "OPEN", 4, "WEEKS", "2026-12-01", "2026-12-05",
                "2026-11-25", "", "DRAFT");
        UsernamePasswordAuthenticationToken hr =
                new UsernamePasswordAuthenticationToken("5", "test");

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> controller.createJob(request, hr));

        assertEquals("INVALID_JOB", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void workerDashboardReturnsMetricsAndWorkerProfile() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(10L))).thenReturn(3L);
        when(jdbc.queryForObject(anyString(), eq(Double.class), eq(10L))).thenReturn(8.5);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq(10L)))
                .thenReturn(java.util.List.of(java.util.Map.of(
                        "username", "Keza Alice", "phone", "0788123456", "gender", "FEMALE",
                        "education", "PRIMARY", "experienceMonths", 6, "skills", "[\"CLEANING\"]",
                        "province", "Kigali City", "district", "Gasabo", "sector", "Kimironko")));

        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken worker =
                new UsernamePasswordAuthenticationToken("10", "worker");

        java.util.Map<String, Object> result = controller.workerDashboard(worker);
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> data = (java.util.Map<String, Object>) result.get("data");

        assertEquals("Keza Alice", data.get("username"));
        assertEquals("Gasabo", data.get("district"));
        assertEquals(8.5, data.get("averageRating"));
    }

    @Test
    void companyApplicationsSelectsRatingAndEmploymentSummaryColumns() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(7L))).thenReturn(3L);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(11L), eq(3L))).thenReturn(1);
        when(jdbc.query(anyString(), any(RowMapper.class), eq(11L))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertTrue(sql.contains("reputation.averageRating"));
            assertTrue(sql.contains("reputation.ratedAssignments"));
            assertTrue(sql.contains("history.completedAssignments"));

            RowMapper<?> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(19L);
            when(rs.getLong("workerId")).thenReturn(23L);
            when(rs.getString("username")).thenReturn("Worker One");
            when(rs.getString("status")).thenReturn("SUBMITTED");
            when(rs.getString("phone")).thenReturn("0788123456");
            when(rs.getString("gender_code")).thenReturn("FEMALE");
            when(rs.getString("education_code")).thenReturn("SECONDARY");
            when(rs.getObject("experience_months")).thenReturn(6);
            when(rs.getInt("experience_months")).thenReturn(6);
            when(rs.getString("skills_json")).thenReturn("[]");
            when(rs.getObject("averageRating")).thenReturn(new BigDecimal("8.50"));
            when(rs.getBigDecimal("averageRating")).thenReturn(new BigDecimal("8.50"));
            when(rs.getObject("ratedAssignments")).thenReturn(2);
            when(rs.getInt("ratedAssignments")).thenReturn(2);
            when(rs.getObject("completedAssignments")).thenReturn(3);
            when(rs.getInt("completedAssignments")).thenReturn(3);
            when(rs.getTimestamp("applied_at")).thenReturn(Timestamp.valueOf("2026-11-19 10:00:00"));
            return List.of(mapper.mapRow(rs, 0));
        });

        JobController controller = new JobController(jdbc, new ObjectMapper());
        UsernamePasswordAuthenticationToken hr =
                new UsernamePasswordAuthenticationToken("7", "test");

        Map<?, ?> data = (Map<?, ?>) controller.companyApplications(11L, hr).get("data");
        List<?> applications = (List<?>) data.get("applications");
        Map<?, ?> application = (Map<?, ?>) applications.get(0);

        assertEquals(8.50, ((BigDecimal) application.get("averageRating")).doubleValue());
        assertEquals(2, application.get("ratedAssignments"));
        assertEquals(3, application.get("completedAssignments"));
    }
}
