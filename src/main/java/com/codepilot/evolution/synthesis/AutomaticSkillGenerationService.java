package com.codepilot.evolution.synthesis;

import com.codepilot.evolution.*;
import com.codepilot.evolution.atom.*;
import com.codepilot.evolution.candidate.*;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.version.*;
import com.codepilot.session.event.SessionEvent;
import java.util.*;
import java.util.function.Function;

/** Converts review-ready candidates into immutable baby versions behind autoGenerate. */
public final class AutomaticSkillGenerationService {
    private final SkillEvolutionConfig config;
    private final AtomStore atoms;
    private final SkillVersionStore versions;
    private final SkillReviewService review;
    private final SkillSynthesizer synthesizer;
    private final String configFingerprint;
    private final com.codepilot.runtime.plugin.RuntimeEventBus events;
    public AutomaticSkillGenerationService(SkillEvolutionConfig config,AtomStore atoms,
                                           SkillVersionStore versions,SkillReviewService review,
                                           SkillSynthesizer synthesizer){
        this.config=config;this.atoms=atoms;this.versions=versions;this.review=review;
        this.synthesizer=synthesizer==null?new RuleBasedSkillSynthesizer():synthesizer;
        this.configFingerprint=com.codepilot.runtime.ConfigSnapshot.fingerprintOf(Map.of(), config, "automatic-generation");
        this.events=null;
    }
    public AutomaticSkillGenerationService(SkillEvolutionConfig config,AtomStore atoms,
                                           SkillVersionStore versions,SkillReviewService review,
                                           SkillSynthesizer synthesizer,String configFingerprint){
        this.config=config;this.atoms=atoms;this.versions=versions;this.review=review;
        this.synthesizer=synthesizer==null?new RuleBasedSkillSynthesizer():synthesizer;
        this.configFingerprint=fingerprint(config,configFingerprint);
        this.events=null;
    }
    public AutomaticSkillGenerationService(SkillEvolutionConfig config,AtomStore atoms,
                                           SkillVersionStore versions,SkillReviewService review,
                                           SkillSynthesizer synthesizer,String configFingerprint,
                                           com.codepilot.runtime.plugin.RuntimeEventBus events){
        this.config=config;this.atoms=atoms;this.versions=versions;this.review=review;
        this.synthesizer=synthesizer==null?new RuleBasedSkillSynthesizer():synthesizer;
        this.configFingerprint=fingerprint(config,configFingerprint);
        this.events=events;
    }
    public List<SkillVersion> generate(EvolutionPipeline.Result result,
                                       Function<String,List<? extends SessionEvent>> sessionLoader,
                                       List<String> profileAllowedTools)throws Exception{
        if(!config.enabled()||config.optedOut()||!config.autoGenerate())return List.of();
        var generated=new ArrayList<SkillVersion>();
        var sourceAtomIds=result.atoms().stream().map(TrajectoryAtom::id)
                .collect(java.util.stream.Collectors.toSet());
        var recoverable=new LinkedHashMap<String,SkillCandidate>();
        for(var routed:result.candidates()) if(routed.candidate()!=null)
            recoverable.put(routed.candidate().id(),routed.candidate());
        // A retry after candidate persistence sees the atom as already processed.
        // Recover its candidate from durable state so generation can resume.
        for(var candidate:review.candidates()) if(candidate.contributions().stream()
                .anyMatch(contribution->sourceAtomIds.contains(contribution.atomId())))
            recoverable.putIfAbsent(candidate.id(),candidate);
        for(SkillCandidate candidate:recoverable.values()){
            if(candidate.status()!=CandidateStatus.READY_FOR_REVIEW)continue;
            publish("generation","started",candidate.id());
            var candidateAtomIds=candidate.contributions().stream().map(SkillContribution::atomId).collect(java.util.stream.Collectors.toSet());
            var evidenceAtoms=atoms.list().stream().filter(atom->candidateAtomIds.contains(atom.id())).toList();
            if(evidenceAtoms.size()!=candidateAtomIds.size())throw new IllegalStateException("candidate evidence is incomplete");
            var sessionIds=evidenceAtoms.stream().map(TrajectoryAtom::sessionId).distinct().toList();
            var evidenceEvents=new ArrayList<SessionEvent>();
            for(String sessionId:sessionIds)evidenceEvents.addAll(sessionLoader.apply(sessionId));
            SkillLifecycleManifest manifest=versions.manifest(candidate.name());
            SkillArtifact current=manifest.main()==null?null:versions.loadArtifact(candidate.name(),manifest.main());
            SkillArtifact artifact=new SkillSynthesisService().synthesize(candidate,evidenceAtoms,evidenceEvents,
                    current,profileAllowedTools,synthesizer,configFingerprint);
            artifact=withRedactionMetadata(artifact,result.redactionRuleVersion(),result.redactionHits());
            SkillVersion version=versions.saveBaby(artifact); generated.add(version);
            publish("generation","saved",candidate.id(),version.id());
            if(config.autoCanary()&&manifest.main()!=null){
                review.promote(candidate.name(),version.id(),SkillReviewService.Target.STAGING,true,
                        "automatic-distillation","validated automatic canary");
            }
        }
        return List.copyOf(generated);
    }
    private void publish(String phase,String status,String detail){
        if(events!=null)events.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                System.currentTimeMillis(),"",phase,status,detail));
    }
    private void publish(String phase,String status,String detail,String versionId){
        if(events!=null)events.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                System.currentTimeMillis(),"","","","",versionId,phase,status,detail));
    }
    private static String fingerprint(SkillEvolutionConfig config,String value){
        return value==null||value.isBlank()
                ?com.codepilot.runtime.ConfigSnapshot.fingerprintOf(Map.of(),config,"automatic-generation")
                :value;
    }
    private static SkillArtifact withRedactionMetadata(SkillArtifact artifact,String ruleVersion,int hits){
        var old=artifact.metadata();
        var validation=new LinkedHashMap<String,Object>(old.validation());
        validation.put("redactionRuleVersion",ruleVersion==null?"":ruleVersion);
        validation.put("redactionHits",Math.max(0,hits));
        var metadata=new SkillArtifactMetadata(old.sourceHash(),old.synthesizer(),old.promptVersion(),
                old.ruleVersion(),old.configFingerprint(),validation,old.evidenceTimeMillis());
        return new SkillArtifact(artifact.name(),artifact.description(),artifact.mode(),artifact.allowedTools(),
                artifact.skillMarkdown(),artifact.references(),artifact.scripts(),artifact.factualSteps(),
                artifact.sourceAtomIds(),artifact.sourceEventSeqs(),metadata);
    }
}
