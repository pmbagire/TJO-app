package rw.tjo.api.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import rw.tjo.api.security.JwtService;
import rw.tjo.api.web.ApiProblem;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final JwtService jwtService = mock(JwtService.class);
    private final AuthService service = new AuthService(jdbc, passwordEncoder, jwtService,
            "01234567890123456789012345678901", "");

    @Test
    void sharedLoginIdentifiesCompanyFromRegisteredCompanyName() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq("TJO Services"),
                eq("TJO Services"), eq("TJO Services"), eq("TJO Services")))
                .thenReturn(List.of(new AuthService.LoginCandidate(42L, "HR", "stored-hash")));
        when(passwordEncoder.matches("SafePass!1", "stored-hash")).thenReturn(true);
        when(jwtService.issue(42L, "HR")).thenReturn("signed-token");

        Map<String, Object> response = service.loginByUsername("TJO Services", "SafePass!1");

        assertEquals(42L, response.get("accountId"));
        assertEquals("HR", response.get("role"));
        assertEquals("signed-token", response.get("token"));
        verify(jdbc).query(org.mockito.ArgumentMatchers.contains("JOIN companies c"),
                any(RowMapper.class), eq("TJO Services"), eq("TJO Services"),
                eq("TJO Services"), eq("TJO Services"));
    }

    @Test
    void sharedLoginIdentifiesWorkerFromRegisteredUsername() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq("Worker Name"),
                eq("Worker Name"), eq("Worker Name"), eq("Worker Name")))
                .thenReturn(List.of(new AuthService.LoginCandidate(
                        19L, "WORKER", "worker-hash")));
        when(passwordEncoder.matches("SafePass!1", "worker-hash")).thenReturn(true);
        when(jwtService.issue(19L, "WORKER")).thenReturn("worker-token");

        Map<String, Object> response = service.loginByUsername("Worker Name", "SafePass!1");

        assertEquals(19L, response.get("accountId"));
        assertEquals("WORKER", response.get("role"));
        assertEquals("worker-token", response.get("token"));
    }

    @Test
    void sharedLoginIdentifiesAdministratorFromRegisteredUsername() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq("System Admin"),
                eq("System Admin"), eq("System Admin"), eq("System Admin")))
                .thenReturn(List.of(new AuthService.LoginCandidate(
                        88L, "ADMIN", "admin-hash")));
        when(passwordEncoder.matches("SafePass!1", "admin-hash")).thenReturn(true);
        when(jwtService.issue(88L, "ADMIN")).thenReturn("admin-token");

        Map<String, Object> response = service.loginByUsername("System Admin", "SafePass!1");

        assertEquals(88L, response.get("accountId"));
        assertEquals("ADMIN", response.get("role"));
        assertEquals("admin-token", response.get("token"));
    }

    @Test
    void sharedLoginRejectsAmbiguousCredentials() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq("Same Name"),
                eq("Same Name"), eq("Same Name"), eq("Same Name")))
                .thenReturn(List.of(
                        new AuthService.LoginCandidate(19L, "WORKER", "worker-hash"),
                        new AuthService.LoginCandidate(42L, "HR", "company-hash")));
        when(passwordEncoder.matches("SafePass!1", "worker-hash")).thenReturn(true);
        when(passwordEncoder.matches("SafePass!1", "company-hash")).thenReturn(true);

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> service.loginByUsername("Same Name", "SafePass!1"));

        assertEquals("INVALID_CREDENTIALS", problem.code());
    }
}
