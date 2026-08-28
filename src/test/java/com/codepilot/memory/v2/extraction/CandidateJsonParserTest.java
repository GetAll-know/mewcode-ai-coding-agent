package com.codepilot.memory.v2.extraction;

import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryType;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CandidateJsonParserTest {
    private final CandidateJsonParser parser = new CandidateJsonParser();

    @Test
    void parsesStrictVersionedBatchAndPerformsOneFenceRepair() throws Exception {
        CandidateBatch batch = parser.parse("```json\n" + validJson("PREFERENCE", "[7]") + "\n```");

        assertEquals(CandidateBatch.CURRENT_SCHEMA_VERSION, batch.schemaVersion());
        assertEquals(MemoryScope.USER, batch.candidates().getFirst().proposedScope());
        assertEquals(MemoryType.PREFERENCE, batch.candidates().getFirst().proposedType());
    }

    @Test
    void rejectsUnknownFieldsAndInvalidEnums() {
        String unknown = validJson("PREFERENCE", "[7]").replace(
                "\"procedureCandidate\":false", "\"procedureCandidate\":false,\"normalizedKey\":\"model-controlled\"");
        CandidateValidationException unknownFailure = assertThrows(
                CandidateValidationException.class, () -> parser.parse(unknown));
        assertEquals("schema-unknown-field", unknownFailure.code());

        CandidateValidationException enumFailure = assertThrows(
                CandidateValidationException.class, () -> parser.parse(validJson("PROCEDURE", "[7]")));
        assertEquals("schema-value", enumFailure.code());
    }

    @Test
    void verifiesEvidenceExistenceAuthorityAndAtomicLimits() throws Exception {
        CandidateBatch preference = parser.parse(validJson("PREFERENCE", "[7]"));
        CandidateValidator validator = new CandidateValidator();
        assertEquals(1, validator.validate(preference, "session-1", Map.of(7L, EvidenceAuthority.USER)).size());

        CandidateValidationException forged = assertThrows(CandidateValidationException.class,
                () -> validator.validate(preference, "session-1", Map.of(8L, EvidenceAuthority.USER)));
        assertEquals("evidence-not-found", forged.code());

        CandidateValidationException wrongAuthority = assertThrows(CandidateValidationException.class,
                () -> validator.validate(preference, "session-1", Map.of(7L, EvidenceAuthority.TOOL)));
        assertEquals("evidence-authority", wrongAuthority.code());

        String multiClaim = validJson("FACT", "[7]").replace("Use Chinese names", "First claim; second claim");
        CandidateValidationException atomic = assertThrows(CandidateValidationException.class,
                () -> validator.validate(parser.parse(multiClaim), "session-1", Map.of(7L, EvidenceAuthority.USER)));
        assertEquals("claim-not-atomic", atomic.code());
    }

    @Test
    void rejectsMismatchedSessionAndUnsupportedSchema() throws Exception {
        CandidateBatch batch = parser.parse(validJson("FACT", "[7]"));
        CandidateValidator validator = new CandidateValidator();
        CandidateValidationException mismatch = assertThrows(CandidateValidationException.class,
                () -> validator.validate(batch, "another-session", Map.of(7L, EvidenceAuthority.USER)));
        assertEquals("session-mismatch", mismatch.code());

        CandidateBatch future = new CandidateBatch("future", "session-1", "extractor-1", batch.candidates());
        CandidateValidationException version = assertThrows(CandidateValidationException.class,
                () -> validator.validate(future, "session-1", Map.of(7L, EvidenceAuthority.USER)));
        assertEquals("schema-version", version.code());
    }

    @Test
    void rejectsSensitiveOrRedactedModelOutputAndDuplicateEvidence() throws Exception {
        CandidateValidator validator = new CandidateValidator();
        CandidateBatch redacted = parser.parse(validJson("FACT", "[7]")
                .replace("Use Chinese names", "Remember [REDACTED]"));
        CandidateValidationException sensitive = assertThrows(CandidateValidationException.class,
                () -> validator.validate(redacted, "session-1", Map.of(7L, EvidenceAuthority.USER)));
        assertEquals("sensitive-output", sensitive.code());

        CandidateBatch duplicate = parser.parse(validJson("FACT", "[7,7]"));
        CandidateValidationException repeated = assertThrows(CandidateValidationException.class,
                () -> validator.validate(duplicate, "session-1", Map.of(7L, EvidenceAuthority.USER)));
        assertEquals("duplicate-evidence", repeated.code());
    }

    private static String validJson(String type, String sequences) {
        return """
                {
                  "schemaVersion":"memory-candidate-v1",
                  "sessionId":"session-1",
                  "extractorVersion":"extractor-1",
                  "candidates":[{
                    "temporaryId":"candidate-1",
                    "proposedScope":"USER",
                    "proposedType":"%s",
                    "title":"Language preference",
                    "atomicClaim":"Use Chinese names",
                    "evidenceEventSeqs":%s,
                    "validUntil":null,
                    "confidence":0.9,
                    "procedureCandidate":false
                  }]
                }
                """.formatted(type, sequences);
    }
}
