package com.codepilot.skill.provider;

import com.codepilot.skill.SkillCatalog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Three-tier, lazy-body, hot-reload provider for filesystem skills. */
public final class FileSystemSkillProvider implements SkillProvider {
    private final String workDir;
    private final List<SkillCatalog.Skill> builtins;
    private volatile SkillCatalog catalog;

    public FileSystemSkillProvider(String workDir) { this(workDir, List.of()); }

    public FileSystemSkillProvider(String workDir, List<SkillCatalog.Skill> builtins) {
        this.workDir = workDir;
        this.builtins = builtins == null ? List.of() : List.copyOf(builtins);
        this.catalog = SkillCatalog.loadCatalog(workDir, this.builtins);
    }

    public List<SkillDescriptor> list() {
        return catalog.list().stream().map(meta -> {
            SkillCatalog.Skill full = catalog.getFull(meta.name()).orElseThrow();
            return descriptor(full, catalog.source(meta.name()));
        }).toList();
    }

    public Optional<SkillCatalog.Skill> load(String name) { return catalog.getFull(name); }
    public String source(String name) { return catalog.source(name); }
    public Map<String, String> errors() { return catalog.loadErrors(); }
    public void reload() { catalog = SkillCatalog.loadCatalog(workDir, builtins); }

    private static SkillDescriptor descriptor(SkillCatalog.Skill skill, String source) {
        String canonical = skill.meta().toString() + "\n" + skill.promptBody();
        try {
            String version = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
            return new SkillDescriptor(skill.meta().name(), skill.meta().description(),
                    skill.meta().mode(), skill.meta().allowedTools(), source,
                    new SkillVersionRef(version));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash skill " + skill.meta().name(), e);
        }
    }
}
