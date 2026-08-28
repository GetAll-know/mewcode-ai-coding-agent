package com.codepilot.skill.provider;

import com.codepilot.skill.SkillCatalog;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface SkillProvider {
    List<SkillDescriptor> list();
    Optional<SkillCatalog.Skill> load(String name);
    String source(String name);
    Map<String, String> errors();
    void reload();
}
