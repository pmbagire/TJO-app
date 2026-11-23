package rw.tjo.api.documents;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import rw.tjo.api.web.ApiProblem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class DocumentController {
    private static final String PDF_TYPE = "application/pdf";
    private final JdbcTemplate jdbc;
    private final Path storageRoot;
    private final long maximumBytes;

    public DocumentController(JdbcTemplate jdbc,
                              @Value("${tjo.document.storage-dir}") String storageDirectory,
                              @Value("${tjo.document.max-bytes}") long maximumBytes) {
        this.jdbc = jdbc;
        this.storageRoot = Paths.get(storageDirectory).toAbsolutePath().normalize();
        this.maximumBytes = maximumBytes;
    }

    @Transactional
    @PostMapping(value = "/worker/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestPart("file") MultipartFile file,
                                      @RequestPart("documentType") String documentType,
                                      Authentication authentication) {
        long workerId = accountId(authentication);
        validateType(documentType);
        if (file == null || file.isEmpty() || file.getSize() > maximumBytes) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_SIZE");
        }
        String originalName = StringUtils.cleanPath(file.getOriginalFilename() == null
                ? "document.pdf" : file.getOriginalFilename());
        if (originalName.contains("..") || !originalName.toLowerCase().endsWith(".pdf")
                || (file.getContentType() != null
                && !PDF_TYPE.equalsIgnoreCase(file.getContentType()))) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_TYPE");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            throw problem(HttpStatus.BAD_REQUEST, "DOCUMENT_READ_FAILED");
        }
        if (!startsWithPdfSignature(content)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_CONTENT");
        }
        String storageKey = UUID.randomUUID().toString();
        Path target = storageRoot.resolve(storageKey).normalize();
        if (!target.startsWith(storageRoot)) {
            throw problem(HttpStatus.INTERNAL_SERVER_ERROR, "DOCUMENT_STORAGE_FAILED");
        }
        try {
            Files.createDirectories(storageRoot);
            Files.write(target, content);
        } catch (IOException exception) {
            throw problem(HttpStatus.INTERNAL_SERVER_ERROR, "DOCUMENT_STORAGE_FAILED");
        }
        try {
            jdbc.update("INSERT INTO worker_documents(worker_id,document_type,original_name,"
                            + "storage_key,content_length) VALUES(?,?,?,?,?)",
                    workerId, documentType, originalName, storageKey, content.length);
            Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            return Map.of("data", Map.of("id", id, "type", documentType,
                    "name", originalName, "size", content.length));
        } catch (RuntimeException exception) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException cleanupException) {
                exception.addSuppressed(cleanupException);
            }
            throw exception;
        }
    }

    @GetMapping("/worker/documents")
    public Map<String, Object> workerDocuments(Authentication authentication) {
        long workerId = accountId(authentication);
        List<Map<String, Object>> documents = jdbc.query(
                "SELECT id,document_type AS type,original_name AS name,content_length AS size,"
                        + "created_at AS createdAt FROM worker_documents WHERE worker_id=? "
                        + "AND active=TRUE ORDER BY created_at DESC",
                (rs, row) -> Map.of("id", rs.getLong("id"), "type", rs.getString("type"),
                        "name", rs.getString("name"), "size", rs.getLong("size"),
                        "createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                workerId);
        return Map.of("data", Map.of("documents", documents));
    }

    @Transactional
    @DeleteMapping("/worker/documents/{documentId}")
    public Map<String, Object> remove(@PathVariable long documentId,
                                      Authentication authentication) {
        int changed = jdbc.update("UPDATE worker_documents SET active=FALSE,"
                        + "removed_at=CURRENT_TIMESTAMP WHERE id=? AND worker_id=? AND active=TRUE",
                documentId, accountId(authentication));
        if (changed == 0) throw problem(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND");
        return Map.of("data", Map.of("status", "REMOVED"));
    }

    @GetMapping("/hr/applications/{applicationId}/documents")
    public Map<String, Object> applicationDocuments(@PathVariable long applicationId,
                                                     Authentication authentication) {
        long companyId = companyId(authentication);
        requireApplicationCompany(applicationId, companyId);
        Long workerId = jdbc.queryForObject(
                "SELECT worker_id FROM applications WHERE id=?", Long.class, applicationId);
        List<Map<String, Object>> documents = jdbc.query(
                "SELECT id,document_type AS type,original_name AS name,content_length AS size,"
                        + "created_at AS createdAt FROM worker_documents WHERE worker_id=? "
                        + "AND active=TRUE ORDER BY created_at DESC",
                (rs, row) -> Map.of("id", rs.getLong("id"), "type", rs.getString("type"),
                        "name", rs.getString("name"), "size", rs.getLong("size"),
                        "createdAt", rs.getTimestamp("createdAt").toInstant().toString()),
                workerId);
        return Map.of("data", Map.of("documents", documents));
    }

    @GetMapping("/worker/documents/{documentId}/content")
    public ResponseEntity<ByteArrayResource> workerDocument(@PathVariable long documentId,
                                                            Authentication authentication) {
        DocumentFile file = findDocument(
                "SELECT storage_key,original_name FROM worker_documents WHERE id=? "
                        + "AND worker_id=? AND active=TRUE",
                documentId, accountId(authentication));
        return download(file);
    }

    @GetMapping("/hr/applications/{applicationId}/documents/{documentId}/content")
    public ResponseEntity<ByteArrayResource> hrDocument(@PathVariable long applicationId,
                                                        @PathVariable long documentId,
                                                        Authentication authentication) {
        long companyId = companyId(authentication);
        requireApplicationCompany(applicationId, companyId);
        Long workerId = jdbc.queryForObject(
                "SELECT worker_id FROM applications WHERE id=?", Long.class, applicationId);
        DocumentFile file = findDocument(
                "SELECT storage_key,original_name FROM worker_documents WHERE id=? "
                        + "AND worker_id=? AND active=TRUE",
                documentId, workerId);
        return download(file);
    }

    private ResponseEntity<ByteArrayResource> download(DocumentFile file) {
        Path target = storageRoot.resolve(file.storageKey()).normalize();
        if (!target.startsWith(storageRoot)) {
            throw problem(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND");
        }
        try {
            byte[] content = Files.readAllBytes(target);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(PDF_TYPE))
                    .contentLength(content.length)
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                            .filename(file.originalName()).build().toString())
                    .body(new ByteArrayResource(content));
        } catch (IOException exception) {
            throw problem(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND");
        }
    }

    private DocumentFile findDocument(String sql, long documentId, long workerId) {
        List<DocumentFile> rows = jdbc.query(sql,
                (rs, row) -> new DocumentFile(rs.getString("storage_key"),
                        rs.getString("original_name")), documentId, workerId);
        if (rows.isEmpty()) throw problem(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND");
        return rows.get(0);
    }

    private void requireApplicationCompany(long applicationId, long companyId) {
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM applications a "
                        + "JOIN jobs j ON j.id=a.job_id WHERE a.id=? AND j.company_id=?",
                Integer.class, applicationId, companyId);
        if (owned == null || owned == 0) {
            throw problem(HttpStatus.NOT_FOUND, "APPLICATION_NOT_FOUND");
        }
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

    private void validateType(String type) {
        if (type == null
                || !List.of("CV", "CERTIFICATE", "EXPERIENCE_LETTER", "OTHER").contains(type)) {
            throw problem(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_CATEGORY");
        }
    }

    private boolean startsWithPdfSignature(byte[] bytes) {
        return bytes.length >= 5 && bytes[0] == '%'
                && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
    }

    private ApiProblem problem(HttpStatus status, String code) {
        return new ApiProblem(status, code);
    }

    private record DocumentFile(String storageKey, String originalName) { }
}
