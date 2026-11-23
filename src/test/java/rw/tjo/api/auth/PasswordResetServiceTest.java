package rw.tjo.api.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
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

class PasswordResetServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final PasswordResetService service =
            new PasswordResetService(jdbc, passwordEncoder);

    @Test
    void resetRequestDoesNotLookUpOrRevealAdministratorAccounts() {
        Map<String, Object> response = service.request("ADMIN", "admin@example.org", "");

        assertEquals("If the account details match, the request will be reviewed by an administrator.",
                response.get("message"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void resetRequestUsesGenericResponseWhenWorkerDetailsDoNotMatch() {
        when(jdbc.query(anyString(), any(RowMapper.class),
                eq("Worker Name"), eq("0788123456"))).thenReturn(List.of());

        Map<String, Object> response = service.request(
                "WORKER", "Worker Name", "0788123456");

        assertEquals("If the account details match, the request will be reviewed by an administrator.",
                response.get("message"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void resetRejectsWeakPasswordBeforeDatabaseAccess() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> service.reset(
                "HR", "hr@example.org", "", "1234567890", "weak"));

        assertEquals("INVALID_PASSWORD", problem.code());
        verifyNoInteractions(jdbc);
    }

    @Test
    void validResetCodeChangesPasswordAndConsumesRequest() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq("TJO Services")))
                .thenReturn(List.of(7L));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(7L)))
                .thenReturn(List.of(Map.of("id", 12L, "hash", "encoded-code",
                        "failedAttempts", 0)));
        when(passwordEncoder.matches("1234567890", "encoded-code")).thenReturn(true);
        when(passwordEncoder.encode("Stronger!Pass1")).thenReturn("encoded-new-password");

        Map<String, Object> response = service.reset(
                "HR", "TJO Services", "", "1234567890", "Stronger!Pass1");

        assertEquals("COMPLETED", response.get("status"));
        verify(jdbc).update("UPDATE accounts SET password_hash=? WHERE id=? "
                        + "AND role IN ('WORKER','HR')", "encoded-new-password", 7L);
        verify(jdbc).update("UPDATE password_reset_requests SET status='COMPLETED',"
                        + "completed_at=CURRENT_TIMESTAMP,reset_code_hash=NULL WHERE id=?", 12L);
    }
}
