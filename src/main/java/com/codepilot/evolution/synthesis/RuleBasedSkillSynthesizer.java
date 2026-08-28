package com.codepilot.evolution.synthesis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Safe local synthesizer used when automatic generation is explicitly enabled. */
public final class RuleBasedSkillSynthesizer implements SkillSynthesizer {
    private static final ObjectMapper MAPPER=new ObjectMapper();
    public SkillArtifact synthesize(SkillSynthesisContext context) throws Exception {
        var candidate=context.candidate();
        var atomIds=context.atoms().stream().map(com.codepilot.evolution.atom.TrajectoryAtom::id).distinct().toList();
        var seqs=context.atoms().stream().flatMap(atom->atom.sourceEventSeqs().stream()).distinct().sorted().toList();
        var steps=context.atoms().stream().map(atom->new FactualStep(
                "Apply the observed approach for: "+atom.intent(),atom.sourceEventSeqs())).toList();
        String markdown="---\nname: "+yaml(candidate.name())+"\ndescription: "+yaml(candidate.description())
                +"\nmode: inline\nallowed_tools: "+MAPPER.writeValueAsString(context.currentlyAllowedTools())
                +"\n---\n\n# Procedure\n\n"
                +context.atoms().stream().map(atom->"- "+atom.summary()).collect(java.util.stream.Collectors.joining("\n"))
                +"\n";
        return new SkillArtifact(candidate.name(),candidate.description(),"inline",
                context.currentlyAllowedTools(),markdown,Map.of(),Map.of(),steps,atomIds,seqs);
    }
    private static String yaml(String value)throws Exception{return MAPPER.writeValueAsString(value==null?"":value);}
}
