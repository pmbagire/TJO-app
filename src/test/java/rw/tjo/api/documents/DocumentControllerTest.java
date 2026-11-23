package rw.tjo.api.documents;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import rw.tjo.api.web.ApiProblem;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocumentControllerTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DocumentController controller = new DocumentController(jdbc,
            Path.of("target", "test-private-documents").toString(), 10 * 1024 * 1024);
    private final UsernamePasswordAuthenticationToken worker =
            new UsernamePasswordAuthenticationToken("12", "test");

    @Test
    void uploadRejectsNonPdfFilename() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "not-a-pdf.txt", "text/plain", "not a pdf".getBytes());

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> controller.upload(file, "OTHER", worker));

        assertEquals("INVALID_DOCUMENT_TYPE", problem.code());
    }

    @Test
    void uploadChecksPdfSignatureRatherThanTrustingExtension() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "renamed.pdf", "application/pdf", "not a pdf".getBytes());

        ApiProblem problem = assertThrows(ApiProblem.class,
                () -> controller.upload(file, "CV", worker));

        assertEquals("INVALID_DOCUMENT_CONTENT", problem.code());
    }

    @Test
    void workerDocumentsReturnsAnEmptyListWhenNoDocumentsExist() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        Map<?, ?> data = (Map<?, ?>) controller.workerDocuments(worker).get("data");

        assertEquals(List.of(), data.get("documents"));
    }
}
