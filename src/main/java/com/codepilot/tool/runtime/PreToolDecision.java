package com.codepilot.tool.runtime;

public sealed interface PreToolDecision permits PreToolDecision.Allow,
        PreToolDecision.Deny, PreToolDecision.Ask {
    record Allow() implements PreToolDecision { }
    record Deny(String reason) implements PreToolDecision { }
    record Ask(String description) implements PreToolDecision { }

    static Allow allow() { return new Allow(); }
    static Deny deny(String reason) { return new Deny(reason); }
    static Ask ask(String description) { return new Ask(description); }
}
