package com.codepilot.runtime.spi;

import com.codepilot.runtime.plugin.ServiceScope;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;

public final class PromptAggregator {
    private PromptAggregator() { }

    public static PromptSnapshot aggregate(String base, ServiceScope scope,
                                           Collection<? extends PromptContributor> contributors)
            throws Exception {
        var sections = new java.util.ArrayList<String>();
        var sources = new java.util.ArrayList<String>();
        if (base != null && !base.isBlank()) { sections.add(base); sources.add("base"); }
        var ordered = contributors == null ? java.util.List.<PromptContributor>of()
                : contributors.stream().sorted(Comparator.comparingInt(PromptContributor::order)
                        .thenComparing(PromptContributor::id)).toList();
        var ids = new LinkedHashSet<String>();
        for (PromptContributor contributor : ordered) {
            if (contributor.id() == null || contributor.id().isBlank())
                throw new IllegalArgumentException("prompt contributor id is required");
            if (!ids.add(contributor.id()))
                throw new IllegalStateException("duplicate prompt contributor id: " + contributor.id());
            String section = contributor.contribute(scope);
            if (section == null || section.isBlank()) continue;
            sections.add(section); sources.add(contributor.id());
        }
        return new PromptSnapshot(String.join("\n\n", sections), sources);
    }
}
