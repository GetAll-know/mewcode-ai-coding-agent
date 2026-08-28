package com.codepilot.runtime.spi;

import com.codepilot.runtime.plugin.ServiceScope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

public final class TurnContextAggregator {
    private TurnContextAggregator() { }

    public static List<Result> aggregate(ServiceScope scope, TurnContextContributor.Request request,
                                         Collection<? extends TurnContextContributor> contributors) {
        var ordered = contributors == null ? List.<TurnContextContributor>of()
                : contributors.stream().sorted(Comparator.comparingInt(TurnContextContributor::order)
                        .thenComparing(TurnContextContributor::id)).toList();
        var ids = new HashSet<String>();
        var results = new ArrayList<Result>();
        for (TurnContextContributor contributor : ordered) {
            if (contributor.id() == null || contributor.id().isBlank()) {
                throw new IllegalArgumentException("turn context contributor id is required");
            }
            if (!ids.add(contributor.id())) {
                throw new IllegalStateException("duplicate turn context contributor id: " + contributor.id());
            }
            try {
                var value = contributor.contribute(scope, request);
                if (value != null && !value.content().isBlank()) results.add(new Result(contributor.id(), contributor.order(), value));
            } catch (Exception failure) {
                results.add(new Result(contributor.id(), contributor.order(),
                        new TurnContextContributor.Contribution("", java.util.Set.of(), 0, "",
                                com.codepilot.security.SensitiveText.error(failure))));
            }
        }
        return List.copyOf(results);
    }

    public record Result(String contributorId, int order, TurnContextContributor.Contribution contribution) { }
}
