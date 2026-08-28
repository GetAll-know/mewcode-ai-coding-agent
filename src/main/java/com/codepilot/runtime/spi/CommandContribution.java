package com.codepilot.runtime.spi;

import com.codepilot.command.Command;
import com.codepilot.command.CommandContext;

import java.util.Objects;
import java.util.function.Function;

/** One executable command contribution. Canonical names and aliases must be globally unique. */
public record CommandContribution(Command command, Function<CommandContext, String> handler) {
    public CommandContribution {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(handler, "handler");
    }
}
