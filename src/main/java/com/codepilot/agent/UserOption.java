package com.codepilot.agent;

/** Presentation-neutral option for an Agent-requested question. */
public record UserOption(String label, String description) {
    public UserOption {
        label = label == null ? "" : label;
        description = description == null ? "" : description;
    }
}
