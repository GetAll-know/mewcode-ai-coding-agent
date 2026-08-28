package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CapabilityManifestTest {

    @Test
    void legacyPluginDescriptorBecomesMigrationCapabilityContract() {
        PluginDescriptor descriptor = new PluginDescriptor(
                "agent-runtime", "1.0.0", Set.of("llm-provider@>=1.0.0"),
                Set.of("telemetry"), Set.of(ScopeType.PROFILE), Void.class);

        CapabilityManifest manifest = CapabilityManifest.legacy(descriptor);

        assertTrue(manifest.offers().stream().anyMatch(offer ->
                offer.key().contract() == LegacyPluginPresence.class
                        && offer.key().qualifier().equals("agent-runtime")));
        CapabilityRequirement required = manifest.requirements().stream()
                .filter(item -> item.key().qualifier().equals("llm-provider"))
                .findFirst().orElseThrow();
        assertEquals(RequirementKind.REQUIRED, required.kind());
        assertEquals(">=1.0.0", required.versionConstraint());
        assertEquals(RequirementKind.OPTIONAL, manifest.requirements().stream()
                .filter(item -> item.key().qualifier().equals("telemetry"))
                .findFirst().orElseThrow().kind());
    }

    @Test
    void newPluginCanDeclareCapabilityWithoutProviderPluginId() {
        CapabilityKey model = CapabilityKey.of(Runnable.class);
        CapabilityManifest manifest = new CapabilityManifest(
                Set.of(new CapabilityOffer(model, "2.1.0", false)),
                Set.of(CapabilityRequirement.required(model)));

        assertEquals("2.1.0", manifest.offers().iterator().next().version());
        assertEquals(SelectionPolicy.EXACT_QUALIFIER,
                manifest.requirements().iterator().next().selection());
    }

    @Test
    void duplicateCapabilityKeysAreRejected() {
        CapabilityKey key = CapabilityKey.of(Runnable.class);
        assertThrows(IllegalArgumentException.class, () -> new CapabilityManifest(
                Set.of(new CapabilityOffer(key, "1.0.0", false),
                        new CapabilityOffer(key, "2.0.0", false)), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CapabilityManifest(
                Set.of(), Set.of(CapabilityRequirement.required(key),
                        CapabilityRequirement.optional(key))));
    }

    @Test
    void capabilityVersionConstraintIsValidatedAndComparable() {
        assertTrue(CapabilityVersion.matches("2.0.0", ">=1.2.0"));
        assertTrue(CapabilityVersion.matches("1.2.0", "1.2.0"));
        assertThrows(IllegalArgumentException.class,
                () -> new CapabilityOffer(CapabilityKey.of(Runnable.class), "latest", false));
        assertThrows(IllegalArgumentException.class,
                () -> new CapabilityRequirement(new CapabilityKey(Runnable.class, ""), "latest",
                        RequirementKind.REQUIRED, SelectionPolicy.EXACT_QUALIFIER));
    }
}
