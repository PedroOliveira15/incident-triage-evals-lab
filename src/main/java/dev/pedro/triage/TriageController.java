package dev.pedro.triage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;

@RestController
final class TriageController {
    private static final int MAX_BYTES = 4096;

    record Recommendation(TriageService.Engine engine, Runbook.Category category, Runbook runbook,
                          Decision.Reason reason, boolean humanReviewRequired) {}

    private final TriageService service;

    TriageController(TriageService service) {
        this.service = service;
    }

    @PostMapping(path = "/api/triage", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    Recommendation triage(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        Decision decision;
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            decision = service.assess(JsonField.read(json, "summary"));
        } catch (JacksonException | IllegalArgumentException | CharacterCodingException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return new Recommendation(service.engine(), decision.runbook().category(), decision.runbook(),
                decision.reason(), true);
    }
}
