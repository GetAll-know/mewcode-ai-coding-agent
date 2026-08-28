package com.codepilot.agent;

import java.util.List;

/** Presentation-neutral question requested by an Agent tool. */
public record UserQuestion(String text, String header, List<UserOption> options,
                           boolean multiSelect) {
    public UserQuestion {
        text = text == null ? "" : text;
        header = header == null ? "" : header;
        options = options == null ? List.of() : List.copyOf(options);
    }
}
