package com.codepilot.prompt.assembly;

import com.codepilot.runtime.plugin.Registration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deterministic prompt/context assembly with explicit contributor failures. */
public final class PromptAssembly {
    private final String baseSystemPrompt;
    private final Map<String, ContextContributor> contributors = new LinkedHashMap<>();

    public PromptAssembly(String baseSystemPrompt) {
        this.baseSystemPrompt = baseSystemPrompt == null ? "" : baseSystemPrompt.strip();
    }

    public synchronized Registration register(ContextContributor contributor) {
        if (contributor == null) throw new IllegalArgumentException("context contributor is required");
        if (contributors.putIfAbsent(contributor.id(), contributor) != null) {
            throw new IllegalStateException("context contributor already registered: " + contributor.id());
        }
        return Registration.once(() -> {
            synchronized (PromptAssembly.this) {
                contributors.remove(contributor.id(), contributor);
            }
        });
    }

    public Result assemble(ContextContributor.Context context) {
        List<ContextContributor> snapshot;
        synchronized (this) { snapshot = new ArrayList<>(contributors.values()); }
        snapshot.sort(Comparator.comparingInt(ContextContributor::order).thenComparing(ContextContributor::id));
        var sections = new ArrayList<PromptSection>();
        var failures = new ArrayList<Failure>();
        for (ContextContributor contributor : snapshot) {
            try {
                List<PromptSection> produced = contributor.contribute(context);
                if (produced != null) sections.addAll(produced);
            } catch (Exception e) {
                if (contributor.required()) throw new PromptAssemblyException(contributor.id(), e);
                failures.add(new Failure(contributor.id(), message(e)));
            }
        }
        sections.sort(Comparator.comparingInt(PromptSection::order).thenComparing(PromptSection::id));
        var ids = new java.util.HashSet<String>();
        for (PromptSection section : sections) {
            if (!ids.add(section.id())) throw new IllegalStateException("duplicate prompt section id: " + section.id());
        }
        var system = new ArrayList<String>();
        if (!baseSystemPrompt.isEmpty()) system.add(baseSystemPrompt);
        var contextSections = new ArrayList<PromptSection>();
        for (PromptSection section : sections) {
            String content = section.budgetedContent();
            if (content.isEmpty()) continue;
            if (section.target() == PromptSection.Target.SYSTEM) system.add(content);
            else contextSections.add(new PromptSection(section.id(), section.order(),
                    section.maxChars(), section.target(), content));
        }
        return new Result(String.join("\n\n", system), List.copyOf(contextSections), List.copyOf(failures));
    }

    private static String message(Exception e) {
        return com.codepilot.security.SensitiveText.error(e);
    }

    public record Failure(String contributorId, String reason) { }
    public record Result(String systemPrompt, List<PromptSection> contextSections,
                         List<Failure> optionalFailures) { }
}
