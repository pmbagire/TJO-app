package rw.tjo.api.employment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.http.HttpStatus;
import rw.tjo.api.web.ApiProblem;

import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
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
import static org.mockito.Mockito.when;

class EmploymentControllerTest {
    private JdbcTemplate jdbc;
    private EmploymentController controller;
    private UsernamePasswordAuthenticationToken hr;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        controller = new EmploymentController(jdbc);
        hr = new UsernamePasswordAuthenticationToken("7", "test");
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(7L))).thenReturn(3L);
    }

    @Test
    void extensionMustMoveTheCurrentEndDateForward() {
        stubActiveAssignment();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.extendAssignment(
                11L, new EmploymentController.ExtensionRequest("2026-12-10", "Project delay"), hr));

        assertEquals("INVALID_EXTENSION_DATE", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void releaseRejectsMissingOutcomeInsteadOfFailingUnexpectedly() {
        stubActiveAssignment();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.releaseAssignment(
                11L, new EmploymentController.ReleaseRequest("2026-12-10", null, "Work ended"), hr));

        assertEquals("INVALID_RELEASE_STATUS", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void invalidPerformanceScoreIsRejectedBeforePersistence() {
        stubActiveAssignment("COMPLETED");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.submitPerformance(
                11L, new EmploymentController.PerformanceRequest(10, 0, 9, 8, 8, 9, ""),
                hr));

        assertEquals("INVALID_PERFORMANCE_RATING", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void bulkReleaseRejectsAnEmptySelectionBeforePersistence() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> controller.bulkRelease(
                new EmploymentController.BulkReleaseRequest(List.of(), "2026-12-10",
                        "COMPLETED", "Season ended"), hr));

        assertEquals("INVALID_BULK_RELEASE", problem.code());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void hrWithoutCompanyAssignmentReceivesForbiddenInsteadOfInternalError() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(7L)))
                .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> controller.companyEmployees(hr));

        assertEquals(HttpStatus.FORBIDDEN, problem.status());
        assertEquals("COMPANY_ACCESS_DENIED", problem.code());
    }

    @Test
    void activeWorkersEndpointReturnsAnEmptyListWhenCompanyHasNoAssignments() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        Map<?, ?> data = (Map<?, ?>) controller.companyEmployees(hr).get("data");

        assertEquals(List.of(), data.get("employees"));
    }

    @Test
    void activeWorkersEndpointMapsAssignmentsWithNullableAttendanceAndRating() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn(11L);
                    when(rs.getLong("workerId")).thenReturn(15L);
                    when(rs.getLong("jobId")).thenReturn(4L);
                    when(rs.getString("jobTitle")).thenReturn("Site assistant");
                    when(rs.getString("companyName")).thenReturn("Example company");
                    when(rs.getString("username")).thenReturn("Worker One");
                    when(rs.getDate("startDate")).thenReturn(Date.valueOf("2026-11-01"));
                    when(rs.getDate("originalEndDate")).thenReturn(Date.valueOf("2026-12-01"));
                    when(rs.getDate("currentEndDate")).thenReturn(Date.valueOf("2026-12-01"));
                    when(rs.getString("status")).thenReturn("ACTIVE");
                    when(rs.getDate("releasedAt")).thenReturn(null);
                    when(rs.getString("releaseReason")).thenReturn(null);
                    when(rs.getObject("presentDays")).thenReturn(null);
                    when(rs.getObject("absentDays")).thenReturn(null);
                    when(rs.getObject("lateDays")).thenReturn(null);
                    when(rs.getObject("rating")).thenReturn(null);
                    when(rs.getString("feedback")).thenReturn(null);
                    return List.of(mapper.mapRow(rs, 0));
                });

        Map<?, ?> data = (Map<?, ?>) controller.companyEmployees(hr).get("data");
        List<?> employees = (List<?>) data.get("employees");

        assertEquals(1, employees.size());
        Map<?, ?> assignment = (Map<?, ?>) employees.get(0);
        assertEquals(11L, assignment.get("id"));
        assertEquals("ACTIVE", assignment.get("status"));
        assertEquals(0, assignment.get("presentDays"));
        assertEquals("", assignment.get("rating"));
    }

    private void stubActiveAssignment() {
        stubActiveAssignment("ACTIVE");
    }

    private void stubActiveAssignment(String status) {
        Map<String, Object> row = Map.of("id", 11L, "workerId", 15L, "status", status,
                "startDate", LocalDate.of(2026, 12, 1),
                "currentEndDate", LocalDate.of(2026, 12, 10));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(row));
    }
}
