package com.codepilot.runtime.spi;

/** Stable host contract for activating an immutable Skill version. */
public interface SkillInstallationService {
    boolean installActive(String skillName) throws Exception;

    void install(String skillName, String versionId) throws Exception;
}
