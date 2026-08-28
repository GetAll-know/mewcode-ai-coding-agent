package com.codepilot.runtime.spi;

import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceScope;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TurnContextAggregatorTest {
    @Test void contributorsAreOrderedAndFailuresDegradeLocally() {
        var request = new TurnContextContributor.Request("p", "project", "a", "s", "t", "q",
                null, List.of(), Set.of(), Set.of(), Set.of(), 100, null);
        TurnContextContributor later = contributor("later", 20, "later");
        TurnContextContributor earlier = contributor("earlier", 10, "earlier");
        TurnContextContributor failed = new TurnContextContributor() {
            public String id() { return "failed"; }
            public int order() { return 15; }
            public Contribution contribute(ServiceScope scope, Request value) { throw new IllegalStateException("private detail"); }
        };
        var results = TurnContextAggregator.aggregate(ServiceScope.global("g"), request,
                List.of(later, failed, earlier));
        assertEquals(List.of("earlier", "failed", "later"),
                results.stream().map(TurnContextAggregator.Result::contributorId).toList());
        assertEquals("private detail", results.get(1).contribution().degradedReason());
    }

    private static TurnContextContributor contributor(String id, int order, String content) {
        return new TurnContextContributor() {
            public String id() { return id; }
            public int order() { return order; }
            public Contribution contribute(ServiceScope scope, Request request) {
                return new Contribution(content, Set.of(), 1, "v1", "");
            }
        };
    }
}
