package com.codepilot.prompt.assembly;

import java.util.List;
import java.util.Map;

public interface ContextContributor {
    String id();
    int order();
    boolean required();
    List<PromptSection> contribute(Context context) throws Exception;

    record Context(String workDir, int iteration, Map<String, Object> attributes) {
        public Context {
            workDir = workDir == null ? "" : workDir;
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
    }

    static ContextContributor fixed(String id, int order, boolean required, PromptSection section) {
        return new ContextContributor() {
            public String id() { return id; }
            public int order() { return order; }
            public boolean required() { return required; }
            public List<PromptSection> contribute(Context context) { return List.of(section); }
        };
    }
}
