package com.codepilot.evolution.canary;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.runtime.plugin.*;
import com.codepilot.session.event.*;
import com.codepilot.telemetry.CanaryRuntimeEvent;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Turns real Skill invocation sessions into persisted canary evaluations and decisions. */
public final class CanaryFeedbackPlugin implements CodePilotPlugin {
    private final SkillEvolutionConfig evolution;
    private final CanaryConfig canary;
    private final CanaryEvaluationStore evaluations;
    private final SkillVersionStore versions;
    private final SkillInstallationPlugin installer;
    private final ConcurrentHashMap<String,List<SessionEvent>> cache=new ConcurrentHashMap<>();
    public CanaryFeedbackPlugin(SkillEvolutionConfig evolution,CanaryConfig canary,
                                CanaryEvaluationStore evaluations,SkillVersionStore versions,
                                SkillInstallationPlugin installer){
        this.evolution=evolution;this.canary=canary;this.evaluations=evaluations;
        this.versions=versions;this.installer=installer;
    }
    public PluginDescriptor descriptor(){return new PluginDescriptor("canary-feedback","1.0.0",
            Set.of(),Set.of(),Set.of(ScopeType.GLOBAL,ScopeType.PROFILE),Void.class);}
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(), Set.of(CapabilityRequirement.required(
                        CapabilityKey.of(com.codepilot.runtime.spi.SkillInstallationService.class)))));
    }
    public Registration mount(PluginContext context){
        if(evolution==null||!evolution.enabled()||evolution.optedOut())return Registration.noop();
        Registration events=context.subscribe(SessionEvent.class,event->cache.compute(event.sessionId(),(id,current)->{
            var copy=new ArrayList<SessionEvent>(current==null?List.of():current);copy.add(event);return List.copyOf(copy);
        }));
        Registration ended=context.subscribe(SessionEnded.class,event->{
            try {
                evaluate(event.sessionId(),context.events());
            } catch(Exception failure) {
                context.events().publish(new CanaryRuntimeEvent(System.currentTimeMillis(), "", "",
                        "feedback", "error:" + failure.getClass().getSimpleName()));
            }
        });
        return Registration.once(()->{events.close();ended.close();cache.clear();});
    }
    private void evaluate(String sessionId,RuntimeEventBus bus)throws Exception{
        List<SessionEvent> session=cache.remove(sessionId);if(session==null||session.isEmpty())return;
        var invocations=new LinkedHashMap<String,SessionEvent>();
        session.stream().filter(e->EventTypes.SKILL_INVOKED.equals(e.type())).forEach(event->{
            String name=event.data().path("name").asText(),version=event.data().path("version").asText();
            if(!name.isBlank()&&!version.isBlank())invocations.put(name+"\0"+version,event);
        });
        for(SessionEvent invocation:invocations.values()){
            String skill=invocation.data().path("name").asText();
            String version=invocation.data().path("version").asText();
            String source=invocation.data().path("source").asText();
            var manifest=versions.manifest(skill);
            CanaryRoute.Lane lane=source.endsWith("/staging") ? CanaryRoute.Lane.STAGING
                    : source.endsWith("/pinned") ? CanaryRoute.Lane.PINNED
                    : source.endsWith("/manual") ? CanaryRoute.Lane.MANUAL
                    : CanaryRoute.Lane.MAIN;
            var route=new CanaryRoute(version,lane,"recorded invocation route");
            VersionEvaluation evaluation=new SkillEvaluator().evaluate(sessionId,skill,route,session,canary,null);
            evaluations.append(evaluation);
            if(canary.enabled()&&manifest.staging()!=null){
                CanaryDecision decision=new CanaryDecisionEngine(versions,bus).decide(
                        skill,manifest.staging(),evaluations.list(),
                        canaryStartedAt(skill, manifest.staging()),canary);
                if(decision.status()==CanaryDecision.Status.PROMOTE)installer.installActive(skill);
            }
        }
    }

    private long canaryStartedAt(String skill, String staging) throws Exception {
        return versions.decisions(skill).stream()
                .filter(decision -> "promote-staging".equals(decision.action()))
                .filter(decision -> staging.equals(decision.versionId()))
                .mapToLong(com.codepilot.evolution.version.SkillDecision::time)
                .max().orElseGet(System::currentTimeMillis);
    }
}
