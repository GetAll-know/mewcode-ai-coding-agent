package com.codepilot.memory.v2.governance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LowSensitivityAuditQueryServiceTest {
    @TempDir Path temporary;

    @Test void queryOmitsActorReasonScopeTargetAndUnknownText() throws Exception {
        ManagementAuditStore store = new ManagementAuditStore(temporary.resolve("audit"));
        String sensitiveTarget = "C:\\private\\project\\memory-title";
        store.append("id-1", "unexpected user query text", "scope-secret", sensitiveTarget,
                "private-actor", "private reason and body", 1, 2, "unexpected exception text", true);
        LowSensitivityAuditQueryService service = new LowSensitivityAuditQueryService(List.of(store));

        var page = service.query(new LowSensitivityAuditQueryService.AuditQuery(Set.of(), Set.of(),
                null, null, 10, ""));

        assertEquals(1, page.entries().size());
        assertEquals(LowSensitivityAuditQueryService.AuditOperation.OTHER, page.entries().getFirst().operation());
        assertEquals(LowSensitivityAuditQueryService.AuditOutcome.OTHER, page.entries().getFirst().outcome());
        assertEquals(24, page.entries().getFirst().targetFingerprint().length());
        String rendered = page.toString();
        assertFalse(rendered.contains("private"));
        assertFalse(rendered.contains("query"));
        assertFalse(rendered.contains("exception"));
        assertFalse(rendered.contains("scope-secret"));
        assertFalse(rendered.contains(sensitiveTarget));
    }

    @Test void queryFiltersAndPaginatesUsingOnlyEnumeratedFields() throws Exception {
        ManagementAuditStore store = new ManagementAuditStore(temporary.resolve("paged"));
        store.append("a", "archive", "scope", "one", "actor", "reason", 2, 3, "archived", true);
        store.append("b", "restore", "scope", "two", "actor", "reason", 3, 4, "restored", true);
        LowSensitivityAuditQueryService service = new LowSensitivityAuditQueryService(List.of(store));

        var archive = service.query(new LowSensitivityAuditQueryService.AuditQuery(
                Set.of(LowSensitivityAuditQueryService.AuditOperation.ARCHIVE), Set.of(), null, null, 1, ""));
        assertEquals(1, archive.entries().size());
        assertEquals(LowSensitivityAuditQueryService.AuditOperation.ARCHIVE, archive.entries().getFirst().operation());
    }
}
