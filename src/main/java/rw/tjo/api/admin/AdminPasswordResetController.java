package rw.tjo.api.admin;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rw.tjo.api.auth.PasswordResetService;

import java.util.Map;

@RestController
@RequestMapping("/admin/password-reset-requests")
public class AdminPasswordResetController {
    private final PasswordResetService passwordResets;

    public AdminPasswordResetController(PasswordResetService passwordResets) {
        this.passwordResets = passwordResets;
    }

    @GetMapping
    public Map<String, Object> requests() {
        return Map.of("data", passwordResets.pendingRequests());
    }

    @PostMapping("/{requestId}/issue")
    public Map<String, Object> issueCode(@PathVariable long requestId,
                                         Authentication authentication) {
        long adminId = Long.parseLong(authentication.getName());
        return Map.of("data", passwordResets.issueCode(requestId, adminId));
    }

    @PostMapping("/{requestId}/deny")
    public Map<String, Object> deny(@PathVariable long requestId,
                                    Authentication authentication) {
        passwordResets.deny(requestId, Long.parseLong(authentication.getName()));
        return Map.of("data", Map.of("status", "DENIED"));
    }
}
