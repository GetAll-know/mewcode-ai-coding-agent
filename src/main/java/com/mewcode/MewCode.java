// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com


package com.mewcode;

import com.mewcode.config.AppConfig;
import com.mewcode.config.ConfigLoader;
import com.mewcode.runtime.RuntimeBootstrap;
import com.mewcode.tui.MewCodeModel;
import com.mewcode.tui.TerminalSupport;

import com.williamcallahan.tui4j.compat.bubbletea.Program;
import com.williamcallahan.tui4j.compat.bubbletea.ProgramOption;

import java.util.List;
import java.nio.file.Path;
import sun.misc.Signal;

public class MewCode {

    public static void main(String[] args) {
        Integer childExit = TerminalSupport.relaunchWindowsUtf8(args);
        if (childExit != null) {
            if (childExit != 0) System.exit(childExit);
            return;
        }
        TerminalSupport.configureConsole();

        // Resolve config path: first CLI arg, then env var, then default
        String configPath = null;
        if (args.length > 0) {
            configPath = args[0];
        } else {
            String envPath = System.getenv("MEWCODE_CONFIG");
            if (envPath != null && !envPath.isBlank()) {
                configPath = envPath;
            }
        }

        AppConfig config;
        try {
            config = ConfigLoader.load(configPath);
        } catch (ConfigLoader.ConfigException e) {
            System.err.println("Configuration error: " + com.mewcode.security.SensitiveText.error(e));
            System.exit(1);
            return;
        }

        TerminalSupport.routeLogsToFile(Path.of(System.getProperty("user.dir")));

        var model = new MewCodeModel(
                config.getProviders(),
                config.getMcpServers() != null ? config.getMcpServers() : List.of(),
                config.getHooks() != null ? config.getHooks() : List.of(),
                RuntimeBootstrap::startProfile
        );

        var program = new Program(model,
                ProgramOption.withFps(20),
                ProgramOption.withAltScreen());

        model.setProgram(program);

        // Re-register SIGINT handler after TUI4J's program.run() starts,
        // overriding the framework's default quit-on-SIGINT behavior.
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            try {
                Signal.handle(new Signal("INT"), sig -> model.handleSigint());
            } catch (IllegalArgumentException ignored) {}
        });

        try {
            program.run();
        } finally {
            System.out.flush();
        }
    }
}
