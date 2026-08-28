package com.codepilot.skill.provider;

import com.codepilot.evolution.canary.*;
import com.codepilot.evolution.synthesis.SkillArtifact;
import com.codepilot.evolution.version.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VersionedSkillProviderTest {
    @TempDir Path temp;
    @Test void stagingRouteLoadsTheExactImmutableVersion() throws Exception {
        var store=new SkillVersionStore(temp.resolve("versions"));
        var main=store.saveBaby(artifact("main body"));
        var staging=store.saveBaby(artifact("staging body"));
        store.writeManifest(new SkillLifecycleManifest("inspect-config",main.id(),staging.id(),List.of(),null,false,List.of()));
        var base=new FileSystemSkillProvider(temp.toString());
        var config=new CanaryConfig(true,false,1.0,1,Duration.ofDays(1),null,false);
        var provider=new VersionedSkillProvider(base,store,config);
        var resolved=provider.resolve("session-a","inspect-config",null);
        assertEquals(staging.id(),resolved.descriptor().version().value());
        assertEquals(CanaryRoute.Lane.STAGING,resolved.route().lane());
        assertTrue(resolved.skill().promptBody().contains("staging body"));
    }
    private static SkillArtifact artifact(String body) {
        String markdown="---\nname: inspect-config\ndescription: inspect config\nmode: inline\n---\n"+body+"\n";
        return new SkillArtifact("inspect-config","inspect config","inline",List.of(),markdown,
                Map.of(),Map.of(),List.of(),List.of(),List.of());
    }
}
