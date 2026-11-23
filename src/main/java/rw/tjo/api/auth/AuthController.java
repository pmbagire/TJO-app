package rw.tjo.api.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/auth")
public class AuthController {
    private final AuthService auth;
    private final PasswordResetService passwordResets;

    public AuthController(AuthService auth, PasswordResetService passwordResets) {
        this.auth = auth;
        this.passwordResets = passwordResets;
    }

    @PostMapping("/worker/register")
    public Map<String, Object> registerWorker(@Valid @RequestBody WorkerRequest request) {
        return Map.of("data", auth.registerWorker(new AuthService.WorkerRegistration(
                request.username(), request.nid(), request.phone(), request.gender(),
                request.province(), request.district(), request.sector(), request.password(),
                request.preferredLanguage())));
    }

    @PostMapping("/company/register")
    public Map<String, Object> registerCompany(@Valid @RequestBody CompanyRequest request) {
        return Map.of("data", auth.registerCompany(new AuthService.CompanyRegistration(
                request.companyName(), request.email(), request.province(), request.district(),
                request.sector(), request.description(), request.password())));
    }

    @PostMapping("/admin/register")
    public Map<String, Object> registerAdmin(@Valid @RequestBody AdminRequest request) {
        return Map.of("data", auth.registerAdmin(new AuthService.AdminRegistration(
                request.displayName(), request.email(), request.password(), request.setupCode())));
    }

    @PostMapping("/worker/login")
    public Map<String, Object> loginWorker(@Valid @RequestBody LoginRequest request) {
        return Map.of("data", auth.loginWorker(request.username(), request.password()));
    }

    @PostMapping("/hr/login")
    public Map<String, Object> loginHr(@Valid @RequestBody LoginRequest request) {
        String email = request.email() == null ? request.login() : request.email();
        return Map.of("data", auth.loginHr(email, request.password()));
    }

    @PostMapping("/admin/login")
    public Map<String, Object> loginAdmin(@Valid @RequestBody LoginRequest request) {
        String email = request.email() == null ? request.login() : request.email();
        return Map.of("data", auth.loginAdmin(email, request.password()));
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody CommonLoginRequest request) {
        return Map.of("data", auth.loginByUsername(request.username(), request.password()));
    }

    @PostMapping("/password-reset/request")
    public Map<String, Object> requestPasswordReset(@RequestBody PasswordResetRequest request) {
        return Map.of("data", passwordResets.request(
                request.role(), request.identifier(), request.phone()));
    }

    @PostMapping("/password-reset/complete")
    public Map<String, Object> completePasswordReset(
            @RequestBody PasswordResetCompletion request) {
        return Map.of("data", passwordResets.reset(request.role(), request.identifier(),
                request.phone(), request.code(), request.newPassword()));
    }

    public record WorkerRequest(
            @NotBlank @Size(max = 80) String username,
            @NotBlank @Pattern(regexp = "\\d{16}") String nid,
            @NotBlank @Pattern(regexp = "07\\d{8}") String phone,
            @NotBlank String gender, @NotBlank String province, @NotBlank String district,
            @NotBlank String sector, @NotBlank String password, String preferredLanguage) { }

    public record CompanyRequest(
            @NotBlank @Size(max = 180) String companyName,
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank String province, @NotBlank String district, @NotBlank String sector,
            @NotBlank @Size(max = 1000) String description, @NotBlank String password) { }

    public record AdminRequest(@NotBlank @Size(max = 120) String displayName,
                               @NotBlank @Email @Size(max = 254) String email,
                               @NotBlank String password, @NotBlank String setupCode) { }

    public record LoginRequest(String username, @Email String email, String login,
                               @NotBlank String password) { }

    public record CommonLoginRequest(@NotBlank String username, @NotBlank String password) { }

    public record PasswordResetRequest(String role, String identifier, String phone) { }

    public record PasswordResetCompletion(String role, String identifier, String phone,
                                          String code, String newPassword) { }
}
