package rw.tjo.api.admin;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import rw.tjo.api.web.ApiProblem;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminControllerTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminController controller = new AdminController(jdbc);
    private final UsernamePasswordAuthenticationToken admin =
            new UsernamePasswordAuthenticationToken("1", "admin");

    @Test
    void companyRejectionRequiresAReason() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.decideCompany(
                2L, new AdminController.DecisionRequest("REJECTED", " "), admin));

        assertEquals("DECISION_REASON_REQUIRED", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void appealDecisionRequiresAnExplanation() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.decideAppeal(
                3L, new AdminController.DecisionRequest("APPROVED", ""), admin));

        assertEquals("DECISION_REASON_REQUIRED", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void invalidCompanyDecisionIsRejectedBeforePersistence() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.decideCompany(
                2L, new AdminController.DecisionRequest("PENDING", "Needs review"), admin));

        assertEquals("INVALID_COMPANY_DECISION", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void activityQueryRejectsUnknownCategories() {
        ApiProblem problem = assertThrows(ApiProblem.class, () ->
                controller.activities("EMPLOYEES", null, null, 0, 100));

        assertEquals("INVALID_ACTIVITY_CATEGORY", problem.code());
        verifyNoInteractions(jdbc);
    }

    @Test
    void activityQueryRejectsInvalidPageSize() {
        ApiProblem problem = assertThrows(ApiProblem.class, () ->
                controller.activities("ALL", null, null, 0, 201));

        assertEquals("INVALID_ACTIVITY_PAGE", problem.code());
        verifyNoInteractions(jdbc);
    }

    @Test
    void activityQueryRejectsReversedDateRange() {
        ApiProblem problem = assertThrows(ApiProblem.class, () ->
                controller.activities("ALL", "2026-02-01", "2026-01-01", 0, 100));

        assertEquals("INVALID_ACTIVITY_DATE_RANGE", problem.code());
        verifyNoInteractions(jdbc);
    }

    @Test
    void activityQueryReturnsFilteredPageAndTotalCount() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(Map.of("id", 4L, "entityType", "APPLICATION",
                        "entityId", 2L, "action", "APPLICATION_SUBMITTED",
                        "reason", "", "createdAt", "2026-01-15T10:00:00Z",
                        "actor", "worker@example.org")));

        Map<String, Object> response = controller.activities(
                "APPLICATIONS", "2026-01-01", "2026-01-31", 0, 50);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) response.get("data");

        assertEquals(1L, data.get("total"));
        assertEquals(0, data.get("offset"));
        assertEquals(50, data.get("limit"));
        assertEquals(1, ((List<?>) data.get("activities")).size());
    }

    @Test
    void companyReportsAreReturnedSeparatelyFromActivities() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(Map.of("id", 4L, "companyId", 8L, "jobId", 12L,
                        "companyName", "Example Ltd", "jobTitle", "Packing",
                        "workerName", "Worker One", "reasonCode", "REQUESTS_FEE",
                        "details", "Asked for money",
                        "createdAt", "2026-11-20T10:00:00Z")));

        Map<String, Object> response = controller.companyReports(0, 50);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) response.get("data");

        assertEquals(1L, data.get("total"));
        assertEquals(0, data.get("offset"));
        assertEquals(1, ((List<?>) data.get("reports")).size());
        verify(jdbc, never()).queryForObject(
                org.mockito.ArgumentMatchers.contains("audit_logs"),
                eq(Long.class), any(Object[].class));
    }
}
