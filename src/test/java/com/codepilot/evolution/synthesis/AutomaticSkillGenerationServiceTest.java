package com.codepilot.evolution.synthesis;

import com.codepilot.evolution.*;
import com.codepilot.evolution.atom.*;
import com.codepilot.evolution.candidate.*;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.session.event.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticSkillGenerationServiceTest {
    @TempDir Path temp;
    @Test void autoGenerateCreatesOneIdempotentBabyVersion() throws Exception {
        var log=events();
        var atoms=new AtomStore(temp.resolve("atoms.jsonl"));
        var candidates=new CandidateStore(temp.resolve("candidates"));
        var config=new SkillEvolutionConfig(true,true,false,false,3,7,7,0.2);
        var result=new EvolutionPipeline(config,new RuleBasedAtomizerProvider(),atoms,candidates,null)
                .process(new TrajectorySource().select(log.sessionId(),log.events(),false),List.of());
        var versions=new SkillVersionStore(temp.resolve("versions"));
        var review=new SkillReviewService(candidates,versions);
        var bus=new com.codepilot.runtime.plugin.RuntimeEventBus();
        var emitted=new java.util.concurrent.CopyOnWriteArrayList<com.codepilot.telemetry.EvolutionRuntimeEvent>();
        bus.subscribe(com.codepilot.telemetry.EvolutionRuntimeEvent.class,emitted::add);
        var service=new AutomaticSkillGenerationService(config,atoms,versions,review,
                new RuleBasedSkillSynthesizer(),null,bus);
        var first=service.generate(result,id->log.events(),List.of("ReadFile"));
        var second=service.generate(result,id->log.events(),List.of("ReadFile"));
        assertEquals(1,first.size());
        assertEquals(first.getFirst().id(),second.getFirst().id());
        assertEquals(1,versions.manifest(first.getFirst().skillName()).baby().size());
        assertEquals(64, versions.loadArtifact(first.getFirst().skillName(), first.getFirst().id())
                .metadata().configFingerprint().length());
        assertEquals(com.codepilot.evolution.trajectory.SecretRedactor.RULE_VERSION,
                versions.loadArtifact(first.getFirst().skillName(), first.getFirst().id())
                        .metadata().validation().get("redactionRuleVersion"));
        assertTrue(emitted.stream().anyMatch(event->"generation".equals(event.phase())
                &&"saved".equals(event.status())));
    }
    @Test void disabledAutoGenerateNeverCallsSynthesizer() throws Exception {
        var calls=new AtomicInteger();
        var config=new SkillEvolutionConfig(true,false,false,false,3,7,7,0.2);
        var atoms=new AtomStore(temp.resolve("off-atoms.jsonl"));
        var candidates=new CandidateStore(temp.resolve("off-candidates"));
        var versions=new SkillVersionStore(temp.resolve("off-versions"));
        var service=new AutomaticSkillGenerationService(config,atoms,versions,
                new SkillReviewService(candidates,versions),context->{calls.incrementAndGet();return null;});
        assertTrue(service.generate(new EvolutionPipeline.Result(List.of(),List.of(),"v",0),id->List.of(),List.of()).isEmpty());
        assertEquals(0,calls.get());
    }
    @Test void restartAfterCandidateSaveResumesVersionGeneration() throws Exception {
        var log=events();
        Path atomsPath=temp.resolve("resume-atoms.jsonl");
        Path candidatesPath=temp.resolve("resume-candidates");
        var config=new SkillEvolutionConfig(true,true,false,false,3,7,7,0.2);
        var firstAtoms=new AtomStore(atomsPath);
        var firstCandidates=new CandidateStore(candidatesPath);
        var firstPipeline=new EvolutionPipeline(config,new RuleBasedAtomizerProvider(),
                firstAtoms,firstCandidates,null);
        firstPipeline.process(new TrajectorySource().select(log.sessionId(),log.events(),false),List.of());

        // Simulate process loss after the candidate was durable but before generation.
        var recoveredAtoms=new AtomStore(atomsPath);
        var recoveredCandidates=new CandidateStore(candidatesPath);
        var retryResult=new EvolutionPipeline(config,new RuleBasedAtomizerProvider(),
                recoveredAtoms,recoveredCandidates,null)
                .process(new TrajectorySource().select(log.sessionId(),log.events(),false),List.of());
        assertNull(retryResult.candidates().getFirst().candidate());
        var versions=new SkillVersionStore(temp.resolve("resume-versions"));
        var service=new AutomaticSkillGenerationService(config,recoveredAtoms,versions,
                new SkillReviewService(recoveredCandidates,versions),null);

        var recovered=service.generate(retryResult,id->log.events(),List.of("ReadFile"));
        var repeated=service.generate(retryResult,id->log.events(),List.of("ReadFile"));

        assertEquals(1,recovered.size());
        assertEquals(recovered.getFirst().id(),repeated.getFirst().id());
        assertEquals(1,versions.manifest(recovered.getFirst().skillName()).baby().size());
    }
    @Test void userOptOutNeverCallsSynthesizerEvenWhenAutomationIsEnabled() throws Exception {
        var calls=new AtomicInteger();
        var config=new SkillEvolutionConfig(true,true,true,false,3,7,7,0.2,
                1,java.time.Duration.ofSeconds(1),30,1,java.time.Duration.ofDays(1),true,false);
        var atoms=new AtomStore(temp.resolve("opt-out-atoms.jsonl"));
        var candidates=new CandidateStore(temp.resolve("opt-out-candidates"));
        var versions=new SkillVersionStore(temp.resolve("opt-out-versions"));
        var service=new AutomaticSkillGenerationService(config,atoms,versions,
                new SkillReviewService(candidates,versions),context->{calls.incrementAndGet();return null;});
        assertTrue(service.generate(new EvolutionPipeline.Result(List.of(),List.of(),"v",0),id->List.of(),List.of()).isEmpty());
        assertEquals(0,calls.get());
    }
    @Test void validatedGenerationCanEnterStagingOnlyWhenRollbackMainExists() throws Exception {
        var log=events();
        var atoms=new AtomStore(temp.resolve("canary-atoms.jsonl"));
        var candidates=new CandidateStore(temp.resolve("canary-candidates"));
        var config=new SkillEvolutionConfig(true,true,true,false,3,7,7,1.0);
        var result=new EvolutionPipeline(config,new RuleBasedAtomizerProvider(),atoms,candidates,null)
                .process(new TrajectorySource().select(log.sessionId(),log.events(),false),List.of());
        var versions=new SkillVersionStore(temp.resolve("canary-versions"));
        var main=versions.saveBaby(new SkillArtifact("inspect-config","old","inline",List.of(),
                "---\nname: inspect-config\ndescription: old\n---\nold",Map.of(),Map.of(),List.of(),List.of(),List.of()));
        versions.writeManifest(new com.codepilot.evolution.version.SkillLifecycleManifest(
                "inspect-config",main.id(),null,List.of(),null,false,List.of()));
        var review=new SkillReviewService(candidates,versions);
        var generated=new AutomaticSkillGenerationService(config,atoms,versions,review,null)
                .generate(result,id->log.events(),List.of("ReadFile"));
        var manifest=versions.manifest("inspect-config");
        assertEquals(main.id(),manifest.main());
        assertEquals(generated.getFirst().id(),manifest.staging());
    }
    private static InMemorySessionEventLog events() throws Exception {
        var log=new InMemorySessionEventLog("generation-session");
        var recorder=new SessionEventRecorder(log);
        recorder.userMessage("inspect config");
        recorder.toolCall("call","ReadFile",Map.of("path","config.yaml"));
        recorder.toolResult("call","ReadFile","ok",false,1);
        recorder.sessionEnded("completed");
        return log;
    }
}
