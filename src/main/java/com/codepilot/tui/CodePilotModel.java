// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.tui;

import com.codepilot.agent.Agent;
import com.codepilot.agent.AgentEvent;
import com.codepilot.command.CommandRegistry;
import com.codepilot.config.HookConfig;
import com.codepilot.config.McpServerConfig;
import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.history.HistoryStore;
import com.codepilot.hook.HookEngine;
import com.codepilot.llm.LlmClient;
import com.codepilot.memory.MemoryManager;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.permission.PermissionMode;
import com.codepilot.permission.PermissionResponse;
import com.codepilot.prompt.PromptBuilder;
import com.codepilot.session.SessionManager;
import com.codepilot.skill.SkillForkHost;
import com.codepilot.plan.PlanFile;
import com.codepilot.subagent.AgentTool;
import com.codepilot.subagent.SubAgentProgress;
import com.codepilot.subagent.SubAgentTaskManager;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.impl.AskUserTool;
import com.codepilot.teams.TeammateProgress;
import com.codepilot.tui.dialog.PlanApprovalDialog;

import com.williamcallahan.tui4j.compat.bubbletea.Command;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.Message;
import com.williamcallahan.tui4j.compat.bubbletea.Model;
import com.williamcallahan.tui4j.compat.bubbletea.Program;
import com.williamcallahan.tui4j.compat.bubbletea.QuitMessage;
import com.williamcallahan.tui4j.compat.bubbletea.UpdateResult;
import com.williamcallahan.tui4j.compat.bubbletea.WindowSizeMessage;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Main TUI model for CodePilot, implementing the Bubble Tea Model interface.
 * <p>
 * P1 MVP: provider selection + streaming chat.
 * Uses a simple inputBuffer with manual key handling (Textarea component deferred to P3).
 */
public class CodePilotModel implements Model {

    private static final String VERSION = "CodePilot v0.1.0";

    private static final Duration POLL_INTERVAL = Duration.ofMillis(50);

    private enum RuntimeUiState { SELECTING, STARTING, READY, FAILED }

    // ── Provider selection ───────────────────────────────────────────────
    private final List<ProviderConfig> providers;
    private final List<McpServerConfig> mcpServers;
    private final List<HookConfig> hookConfigs;
    private HookEngine hookEngine;
    private int providerCursor;
    private ProviderConfig selectedProvider;
    private RuntimeUiState runtimeUiState;
    private String runtimeFailure = "";

    // ── Core state ──────────────────────────────────────────────────────
    private AppState state;
    private LlmClient client;
    private ConversationManager conversation;
    private Agent agent;
    private ToolRegistry registry;
    private PermissionChecker permChecker;

    // ── Chat display ────────────────────────────────────────────────────
    private final List<ChatMessage> chatMessages;
    private final StringBuilder streamBuf;
    private final StringBuilder inputBuffer;
    private boolean streaming;
    private boolean userHasSentMessage;
    private boolean currentTurnHadOutput;
    private boolean currentTurnFailed;

    // ── Streaming infrastructure ─────────────────────────────────────────
    private BlockingQueue<AgentEvent> agentQueue;
    private CompletableFuture<PermissionResponse> pendingPermission;
    private boolean permDialog;
    private String permToolName;
    private String permDesc;
    private int permCursor;
    private Program program;
    private com.codepilot.runtime.lifecycle.BackgroundTaskScope backgroundTasks =
            new com.codepilot.runtime.lifecycle.BackgroundTaskScope(Duration.ofSeconds(2));

    // ── Rewind dialog ───────────────────────────────────────────────────
    private boolean rewindDialog;
    private int rewindPhase;       // 0=snapshot list, 1=restore options
    private int rewindCursor;
    private int rewindOptionCursor;
    private java.util.List<com.codepilot.filehistory.FileHistory.Snapshot> rewindSnapshots;
    private com.codepilot.filehistory.FileHistory fileHistory;

    private static final String[] REWIND_OPTIONS = {
            "Restore code and conversation",
            "Restore conversation only",
            "Restore code only",
            "Never mind"
    };

    // ── AskUser dialog ──────────────────────────────────────────────────
    private final com.codepilot.tui.dialog.AskUserDialog askUserDialogState = new com.codepilot.tui.dialog.AskUserDialog();
    private CompletableFuture<Map<String, String>> askUserFuture;
    private AskUserTool askUserTool;

    // ── Advanced features ─────────────────────────────────────────────
    private com.codepilot.runtime.spi.SkillExecutionService skillExecution;
    private String instructionsContent = "";

    // ── Slash menu ────────────────────────────────────────────────────
    private CommandRegistry cmdRegistry;
    private boolean slashMenuOpen;
    private List<com.codepilot.command.Command> slashMatches = new ArrayList<>();
    private int slashCursor;

    // ── Command history ─────────────────────────────────────────────────
    private final HistoryStore historyStore = new HistoryStore();
    private int historyIndex = -1;
    private String historyDraft = "";

    // ── @ file menu ──────────────────────────────────────────────────
    private boolean atMenuOpen;
    private List<String> atMatches = new ArrayList<>();

    private int atCursor;

    // ── Resume ──────────────────────────────────────────────────────────
    private List<com.codepilot.session.SessionManager.SessionInfo> resumeSessions = new ArrayList<>();
    private List<com.codepilot.session.SessionManager.SessionInfo> resumeFiltered = new ArrayList<>();
    private int resumeCursor;
    private String resumeSearch = "";

    // ── Session tracking ────────────────────────────────────────────────
    private String sessionId;
    private com.codepilot.session.event.SessionEventRecorder sessionRecorder;

    // ── Plugin runtime and Skill Evolution services ─────────────────────
    private com.codepilot.runtime.ProfileApplicationRuntime profileRuntime;
    private final com.codepilot.runtime.ProfileRuntimeLauncher runtimeLauncher;

    // ── Plan mode ────────────────────────────────────────────────────
    private PermissionMode prePlanMode = PermissionMode.DEFAULT;
    private final PlanApprovalDialog planApprovalDialog = new PlanApprovalDialog();

    // ── Tool blocks (accumulated during a turn, archived on TurnComplete) ──
    private final List<ChatMessage.ToolBlockInfo> toolBlocks = new ArrayList<>();
    private ChatMessage.SubAgentBlockState activeSubAgent;

    // ── Sub-agent infrastructure ────────────────────────────────────────
    private SubAgentTaskManager subAgentTaskManager;
    private AgentTool agentToolRef;

    // ── Team infrastructure ────────────────────────────────────────────
    private final com.codepilot.teams.TeamManager teamManager = new com.codepilot.teams.TeamManager();
    private final ConcurrentLinkedQueue<SubAgentProgress> subAgentProgressQueue = new ConcurrentLinkedQueue<>();

    // ── MCP status ──────────────────────────────────────────────────────
    private volatile boolean mcpConnecting;
    private boolean pendingSingleProviderInit;
    private volatile String mcpInstructions = "";
    private volatile boolean mcpInstructionsOk;
    private volatile String mcpServerInfo = "";

    // ── Scroll tracking ─────────────────────────────────────────────────
    private int scrollOffset;
    private boolean userScrolled;

    // ── Spinner ─────────────────────────────────────────────────────────
    private static final String[] SPINNER_FRAMES = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};
    private int spinnerFrame = 0;

    private String thinkingVerb = "";
    private long thinkingStartMs;

    // ── Layout ──────────────────────────────────────────────────────────
    private int width;
    private int height;

    // ── Token counters ──────────────────────────────────────────────────
    private int totalInput;
    private int totalOutput;

    // ── Custom message for agent events ─────────────────────────────────
    public record AgentEventMessage() implements Message {}
    public record MailboxPollMessage() implements Message {}
    public record InitializeRuntimeMessage() implements Message {}

    public CodePilotModel(List<ProviderConfig> providers, List<McpServerConfig> mcpServers,
                        List<HookConfig> hookConfigs,
                        com.codepilot.runtime.ProfileRuntimeLauncher runtimeLauncher) {
        this.providers = providers != null ? providers : List.of();
        this.mcpServers = mcpServers != null ? mcpServers : List.of();
        this.hookConfigs = hookConfigs != null ? hookConfigs : List.of();
        this.runtimeLauncher = java.util.Objects.requireNonNull(runtimeLauncher, "runtimeLauncher");
        if (this.providers.size() == 1) {
            this.selectedProvider = this.providers.get(0);
            this.state = AppState.CHAT;
            this.pendingSingleProviderInit = true;
            this.runtimeUiState = RuntimeUiState.STARTING;
        } else {
            this.state = AppState.PROVIDER_SELECT;
            this.runtimeUiState = RuntimeUiState.SELECTING;
        }
        this.chatMessages = new ArrayList<>();
        this.streamBuf = new StringBuilder();
        this.inputBuffer = new StringBuilder();
        this.conversation = new ConversationManager();
        this.cmdRegistry = new CommandRegistry();
        this.historyStore.load();
        this.width = 80;
        this.height = 24;

    }

    /**
     * Stores a reference to the running Program so we can send messages from
     * background threads (e.g., the streaming poller).
     */
    public void setProgram(Program program) {
        this.program = program;
    }

    /**
     * Called from the SIGINT handler. If streaming, interrupts the response;
     * otherwise sends a QuitMessage to exit the application.
     */
    public void handleSigint() {
        if (streaming) {
            savePartialResponse();
            if (program != null) {
                program.send(new AgentEventMessage());
            }
        } else {
            if (program != null) {
                program.send(new QuitMessage());
            }
        }
    }

    // ────────────────────────────────────────────────────────────────────
    // Model interface
    // ────────────────────────────────────────────────────────────────────

    @Override
    public Command init() {
        return InitializeRuntimeMessage::new;
    }

    @Override
    public UpdateResult<? extends Model> update(Message msg) {
        if (msg instanceof InitializeRuntimeMessage) {
            if (pendingSingleProviderInit) {
                pendingSingleProviderInit = false;
                initializeProvider();
            }
            return UpdateResult.from(this, Command.checkWindowSize());
        }
        if (pendingSingleProviderInit) {
            pendingSingleProviderInit = false;
            initializeProvider();
        }

        // ── Window resize ───────────────────────────────────────────────
        if (msg instanceof WindowSizeMessage wsm) {
            this.width = wsm.width();
            this.height = wsm.height();
            return UpdateResult.from(this);
        }

        // ── Ctrl+C / QuitMessage: interrupt streaming or quit ──────────
        if (msg instanceof QuitMessage) {
            if (streaming) {
                savePartialResponse();
                return UpdateResult.from(this);
            } else {
                endAndCloseSession("quit");
            }
        }
        if (msg instanceof KeyPressMessage kpm && kpm.key().equals("ctrl+c")) {
            if (streaming) {
                savePartialResponse();
                return UpdateResult.from(this);
            }
            endAndCloseSession("quit");
            return UpdateResult.from(this, QuitMessage::new);
        }

        // ── Mouse events ────────────────────────────────────────────────
        if (msg instanceof com.williamcallahan.tui4j.compat.bubbletea.input.MouseMessage mm) {
            var btn = mm.getButton();
            if (btn == com.williamcallahan.tui4j.compat.bubbletea.input.MouseButton.MouseButtonWheelUp) {
                // scroll up — no viewport component, so this is a no-op for now
            } else if (btn == com.williamcallahan.tui4j.compat.bubbletea.input.MouseButton.MouseButtonWheelDown) {
                // scroll down
            }
            return UpdateResult.from(this);
        }

        // ── Agent streaming events ──────────────────────────────────────
        if (msg instanceof AgentEventMessage) {
            if (streaming) spinnerFrame++;
            return handleAgentEvents();
        }

        if (msg instanceof MailboxPollMessage) {
            if (streaming) {
                var poll = Command.tick(Duration.ofSeconds(2), t -> new MailboxPollMessage());
                return UpdateResult.from(this, poll);
            }
            var notes = new java.util.ArrayList<String>();
            notes.addAll(com.codepilot.teams.TeammateRunner.drainLeadMailbox(teamManager));
            if (subAgentTaskManager != null) {
                for (var n : subAgentTaskManager.drainNotifications()) {
                    notes.add("<task-notification>\n<task_id>" + n.taskId() + "</task_id>\n"
                            + "<status>" + n.status() + "</status>\n"
                            + "<result>" + n.output() + "</result>\n</task-notification>");
                }
            }
            if (notes.isEmpty()) {
                var poll = Command.tick(Duration.ofSeconds(2), t -> new MailboxPollMessage());
                return UpdateResult.from(this, poll);
            }
            for (String note : notes) {
                conversation.addSystemReminder(note);
            }
            streaming = true;
            currentTurnHadOutput = false;
            currentTurnFailed = false;
            thinkingStartMs = System.currentTimeMillis();
            thinkingVerb = SpinnerVerbs.random();
            streamBuf.setLength(0);
            toolBlocks.clear();
            agentQueue = agent.run(conversation);
            var pollCmd = Command.tick(POLL_INTERVAL, t -> new AgentEventMessage());
            return UpdateResult.from(this, pollCmd);
        }

        // ── Permission dialog ────────────────────────────────────────────
        if (msg instanceof KeyPressMessage kpm && permDialog) {
            return handlePermDialogKey(kpm);
        }

        // ── Rewind dialog ────────────────────────────────────────────────
        if (msg instanceof KeyPressMessage kpm && rewindDialog) {
            return handleRewindKey(kpm);
        }

        // ── Plan approval dialog ────────────────────────────────────────
        if (msg instanceof KeyPressMessage kpm && planApprovalDialog.isActive()) {
            return handlePlanApprovalKey(kpm);
        }

        // ── AskUser dialog ──────────────────────────────────────────────
        if (msg instanceof KeyPressMessage kpm && askUserDialogState.isActive()) {
            return handleAskUserDialogKey(kpm);
        }

        // ── Dispatch to state-specific handler ──────────────────────────
        if (msg instanceof KeyPressMessage kpm) {
            return switch (state) {
                case PROVIDER_SELECT -> handleProviderSelectKey(kpm);
                case CHAT -> handleChatKey(kpm);
                case RESUME -> handleResumeKey(kpm);
            };
        }

        return UpdateResult.from(this);
    }

    @Override
    public String view() {
        String rendered = switch (state) {
            case PROVIDER_SELECT -> viewProviderSelect();
            case CHAT -> viewChat();
            case RESUME -> viewResume();
        };
        return fitToViewport(rendered, height);
    }

    // ────────────────────────────────────────────────────────────────────
    // Provider selection
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleProviderSelectKey(KeyPressMessage kpm) {
        String key = kpm.key();
        return switch (key) {
            case "up", "k" -> {
                if (providerCursor > 0) providerCursor--;
                yield UpdateResult.from(this);
            }
            case "down", "j" -> {
                if (providerCursor < providers.size() - 1) providerCursor++;
                yield UpdateResult.from(this);
            }
            case "enter" -> {
                if (providers.isEmpty()) yield UpdateResult.from(this);
                selectedProvider = providers.get(providerCursor);
                initializeProvider();
                state = AppState.CHAT;
                yield UpdateResult.from(this);
            }
            default -> UpdateResult.from(this);
        };
    }

    private void initializeProvider() {
        runtimeUiState = RuntimeUiState.STARTING;
        runtimeFailure = "";
        try {
            String workDir = System.getProperty("user.dir");
            sessionId = com.codepilot.session.SessionManager.newId();

            var env = PromptBuilder.detectEnvironment(selectedProvider.getModel());
            instructionsContent = MemoryManager.loadInstructions(workDir);
            var options = new PromptBuilder.BuildOptions(null);
            String systemPrompt = PromptBuilder.buildSystemPrompt(env, options);
            String protocol = selectedProvider.getProtocol();

            closeBackgroundThreads();
            closeSessionEventStore();
            closePluginRuntime();
            profileRuntime = runtimeLauncher.start(
                    new com.codepilot.runtime.ProfileRuntimeLauncher.Request(
                            Path.of(workDir), sessionId, selectedProvider, systemPrompt,
                            mcpServers, hookConfigs, teamManager, this::handleSubAgentProgress));
            client = profileRuntime.llm();
            permChecker = profileRuntime.permissions();
            hookEngine = profileRuntime.hooks();
            skillExecution = profileRuntime.skillExecution();
            var toolServices = profileRuntime.applicationTools();
            subAgentTaskManager = toolServices.subAgentTasks();
            cmdRegistry = new CommandRegistry();
            profileRuntime.commandContributions().forEach(contribution ->
                    cmdRegistry.register(contribution.command(), contribution.handler()));

            sessionRecorder = profileRuntime.openSession(sessionId, false);
            sessionRecorder.sessionStarted(new com.codepilot.session.event.SessionHeader(
                    1, Path.of(workDir).toAbsolutePath().normalize().toString(),
                    System.currentTimeMillis(), "", null, false));
            if (!instructionsContent.isBlank()) {
                sessionRecorder.contextInjected("project-instructions", instructionsContent);
            }
            fileHistory = new com.codepilot.filehistory.FileHistory(workDir, sessionId);
            var fileStateCache = new com.codepilot.tool.FileStateCache();
            agent = profileRuntime.createAgent(sessionId);
            registry = agent.getRegistry();
            askUserTool = toolServices.askUserTool(registry);
            agentToolRef = toolServices.agentTool(registry);
            for (var t : registry.listTools()) {
                if (t instanceof com.codepilot.tool.impl.EditFileTool ef) { ef.setFileHistory(fileHistory); ef.setFileStateCache(fileStateCache); }
                if (t instanceof com.codepilot.tool.impl.WriteFileTool wf) { wf.setFileHistory(fileHistory); wf.setFileStateCache(fileStateCache); }
                if (t instanceof com.codepilot.tool.impl.ReadFileTool rf) rf.setFileStateCache(fileStateCache);
            }
            agent.setFileHistory(fileHistory);
            agent.setInstructions(instructionsContent);
            agent.setWorkDir(workDir);
            agent.setSystemPrompt(systemPrompt);

            // Team notification drain: team mailbox + sub-agent task notifications
            final var teamMgrCapture = teamManager;
            agent.setNotificationFn(() -> {
                var notes = new java.util.ArrayList<String>();
                // Drain team mailbox (ch15)
                notes.addAll(com.codepilot.teams.TeammateRunner.drainLeadMailbox(teamMgrCapture));
                // Drain background task notifications (ch13)
                if (subAgentTaskManager != null) {
                    for (var n : subAgentTaskManager.drainNotifications()) {
                        notes.add("<task-notification>Task %s: %s (%s)</task-notification>"
                                .formatted(n.taskId(), n.name(), n.status()));
                    }
                }
                return notes;
            });

            // Coordinator mode: restrict Lead's tools when teams exist
            agent.setToolNameFilter(name -> {
                if (teamMgrCapture.listTeams().isEmpty()) return true;
                return com.codepilot.teams.Coordinator.isCoordinatorTool(name);
            });

            if (!mcpServers.isEmpty()) {
                mcpConnecting = true;
                startBackgroundThread("mcp-connect", () -> {
                    try {
                        var mcpManager = profileRuntime.mcp();
                        var result = mcpManager.connectAll();
                        mcpServerInfo = "Connected to %d MCP server(s), %d tools registered".formatted(
                            result.servers().size(), result.tools().size());
                        synchronized (chatMessages) {
                            for (var e : result.errors()) {
                                chatMessages.add(new ChatMessage("error", "MCP: " + e));
                            }
                        }
                        var mcpParts = new ArrayList<String>();
                        for (var s : result.servers()) {
                            var sb2 = new StringBuilder();
                            sb2.append("## ").append(s.name()).append("\n");
                            if (s.instructions() != null && !s.instructions().isBlank()) {
                                sb2.append(s.instructions()).append("\n");
                            }
                            var toolNames = registry.listTools().stream()
                                    .filter(t -> t.name().startsWith("mcp__" + s.name() + "__"))
                                    .map(com.codepilot.tool.Tool::name)
                                    .toList();
                            if (!toolNames.isEmpty()) {
                                sb2.append("\nAvailable tools: ").append(String.join(", ", toolNames));
                            }
                            mcpParts.add(sb2.toString());
                        }
                        if (!mcpParts.isEmpty()) {
                            mcpInstructions = "# MCP Server Instructions\n\n"
                                    + "The following MCP servers are connected. Use their tools when the user asks.\n\n"
                                    + String.join("\n\n", mcpParts);
                        }
                    } catch (Exception e) {
                        synchronized (chatMessages) {
                            chatMessages.add(new ChatMessage("error", "MCP init failed: " + safeError(e)));
                        }
                    } finally {
                        mcpConnecting = false;
                    }
                });
            }

            wireSkillsToAgent();

            fireHook(HookEngine.EventName.SESSION_START, null, null);
            runtimeUiState = RuntimeUiState.READY;

        } catch (Exception e) {
            runtimeUiState = RuntimeUiState.FAILED;
            runtimeFailure = safeError(e);
            chatMessages.add(new ChatMessage("error",
                    "运行时初始化失败：" + runtimeFailure));
        }
    }

    private void wireSkillsToAgent() {
        if (skillExecution == null || cmdRegistry == null) return;
        for (var descriptor : skillExecution.list()) {
            registerSkillCommand(descriptor.name());
        }
    }

    private void registerSkillCommand(String name) {
        if (cmdRegistry.find(name).isPresent()) return;
        var view = skillExecution.list().stream().filter(value -> value.name().equals(name))
                .findFirst().orElse(null);
        if (view == null) return;
        var cmd = new com.codepilot.command.Command(name, view.description() + " [skill]",
                              new String[]{}, com.codepilot.command.Command.CommandType.PROMPT, false);

        String captured = name;
        cmdRegistry.register(cmd, ctx -> {
            var result = skillExecution.execute(captured, ctx.args(), sessionId, agent,
                    new SkillForkHost() {
                    public void activateSkill(String skillName, String body) { agent.activateSkill(skillName, body); }
                    public void setToolFilter(java.util.function.Predicate<String> filter) { agent.setToolFilter(filter); }
                    public ToolRegistry toolRegistry() { return registry; }
                    public boolean isToolAllowed(String toolName) { return agent.isToolAllowed(toolName); }
                    public void recordSkillInvocation(com.codepilot.skill.SkillHost.Invocation invocation,
                                                      String body) { agent.recordSkillInvocation(invocation, body); }
                    public String runSubAgent(String body, List<com.codepilot.conversation.Message> seed,
                                              List<String> allowedTools, String model) {
                        return agentToolRef.executeSkillFork(captured, body, seed, allowedTools, model);
                    }
                    public List<com.codepilot.conversation.Message> snapshotParentMessages() {
                        return conversation.getMessages();
                    }
                    });
            if (result.forked()) chatMessages.add(new ChatMessage("assistant", result.output()));
            return "";
        });
    }

    private String renderBanner() {
        String modelName = selectedProvider != null ? selectedProvider.getModel() : "";
        String workDir = System.getProperty("user.dir");
        String project = Path.of(workDir).toAbsolutePath().normalize().getFileName().toString();
        int contentWidth = Math.max(width - 4, 20);
        String details = "模型  " + modelName + "    项目  " + project;
        return Styles.banner.render("  CodePilot") + Styles.bannerDim.render("  v0.1.0") + "\n"
                + Styles.bannerDim.render("  " + TerminalText.truncateMiddle(details, contentWidth)) + "\n"
                + Styles.bannerDim.render("  " + TerminalText.truncateMiddle(workDir, contentWidth));
    }

    private String viewProviderSelect() {
        var sb = new StringBuilder();
        sb.append("\n");
        sb.append(renderBanner());
        sb.append("\n\n");
        sb.append(Styles.selectLabel.render("  Select a Provider"));
        sb.append("\n\n");

        for (int i = 0; i < providers.size(); i++) {
            var p = providers.get(i);
            String label = p.getName() + " (" + p.getModel() + ")";
            if (i == providerCursor) {
                sb.append(Styles.selectedItem.render("  ❯ " + label));
            } else {
                sb.append(Styles.normalItem.render("    " + label));
            }
            sb.append("\n");
        }

        sb.append("\n");
        sb.append(Styles.statusBar.render("  j/k to move · enter to select · ctrl+c to quit"));
        sb.append("\n");
        return sb.toString();
    }

    // ────────────────────────────────────────────────────────────────────
    // Chat
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleChatKey(KeyPressMessage kpm) {
        String key = kpm.key();

        // shift+tab: cycle permission mode
        if (key.equals("shift+tab") && !streaming && permChecker != null) {
            var current = permChecker.getMode();
            var next = switch (current) {
                case DEFAULT -> PermissionMode.ACCEPT_EDITS;
                case ACCEPT_EDITS -> PermissionMode.PLAN;
                case PLAN -> PermissionMode.BYPASS;
                case BYPASS -> PermissionMode.DEFAULT;
            };
            permChecker.setMode(next);
            // Status bar already shows the mode — no need for a chat message
            return UpdateResult.from(this);
        }

        // ctrl+o: toggle tool block fold/unfold
        if (key.equals("ctrl+o")) {
            for (var msg : chatMessages) {
                if ("tool_group".equals(msg.role) || "tool_collapsed".equals(msg.role)
                        || "sub_agent".equals(msg.role)) {
                    msg.expanded = !msg.expanded;
                }
            }
            return UpdateResult.from(this);
        }

        // ctrl+j: insert newline without sending
        if (key.equals("ctrl+j")) {
            inputBuffer.append('\n');
            return UpdateResult.from(this);
        }

        // escape during streaming: move agent to background
        if (key.equals("escape") && streaming) {
            chatMessages.add(new ChatMessage("system",
                    "Agent moved to background. You will be notified when it completes."));
            streaming = false;
            agentQueue = null;
            return UpdateResult.from(this);
        }

        // pgup/pgdown/home/end: viewport scrolling
        if (key.equals("pgup")) {
            scrollOffset = Math.min(scrollOffset + Math.max(height - 6, 1), chatMessages.size());
            userScrolled = true;
            return UpdateResult.from(this);
        }
        if (key.equals("pgdown")) {
            scrollOffset = Math.max(scrollOffset - Math.max(height - 6, 1), 0);
            userScrolled = scrollOffset > 0;
            return UpdateResult.from(this);
        }
        if (key.equals("home")) {
            scrollOffset = Math.max(chatMessages.size() - 1, 0);
            userScrolled = true;
            return UpdateResult.from(this);
        }
        if (key.equals("end")) {
            scrollOffset = 0;
            userScrolled = false;
            return UpdateResult.from(this);
        }

        // Slash menu open: handle navigation
        if (slashMenuOpen) {
            return switch (key) {
                case "up" -> {
                    if (slashCursor > 0) slashCursor--;
                    yield UpdateResult.from(this);
                }
                case "down" -> {
                    if (slashCursor < slashMatches.size() - 1) slashCursor++;
                    yield UpdateResult.from(this);
                }
                case "enter", "tab" -> {
                    if (!slashMatches.isEmpty()) {
                        var cmd = slashMatches.get(slashCursor);
                        inputBuffer.setLength(0);
                        slashMenuOpen = false;
                        yield executeSlashCommand(cmd, "");
                    }
                    yield UpdateResult.from(this);
                }
                case "escape" -> {
                    slashMenuOpen = false;
                    yield UpdateResult.from(this);
                }
                default -> {
                    if (key.equals("backspace") || key.equals("ctrl+h")) {
                        if (!inputBuffer.isEmpty()) inputBuffer.deleteCharAt(inputBuffer.length() - 1);
                        updateSlashMenu();
                    } else {
                        char[] runes = kpm.runes();
                        if (runes != null && runes.length > 0) {
                            for (char ch : runes) if (ch >= 32) inputBuffer.append(ch);
                        } else if (key.length() == 1 && key.charAt(0) >= 32) {
                            inputBuffer.append(key.charAt(0));
                        }
                        updateSlashMenu();
                    }
                    yield UpdateResult.from(this);
                }
            };
        }

        // @ file menu open: handle navigation
        if (atMenuOpen) {
            return switch (key) {
                case "up" -> { if (atCursor > 0) atCursor--; yield UpdateResult.from(this); }
                case "down" -> { if (atCursor < atMatches.size() - 1) atCursor++; yield UpdateResult.from(this); }
                case "enter", "tab" -> {
                    if (!atMatches.isEmpty()) {
                        String selected = atMatches.get(atCursor);
                        int atIdx = inputBuffer.lastIndexOf("@");
                        if (atIdx >= 0) inputBuffer.replace(atIdx, inputBuffer.length(), "@" + selected + " ");
                    }
                    atMenuOpen = false;
                    yield UpdateResult.from(this);
                }
                case "escape" -> { atMenuOpen = false; yield UpdateResult.from(this); }
                default -> {
                    if (key.equals("backspace") || key.equals("ctrl+h")) {
                        if (!inputBuffer.isEmpty()) inputBuffer.deleteCharAt(inputBuffer.length() - 1);
                        updateAtMenu();
                    } else {
                        char[] runes = kpm.runes();
                        if (runes != null && runes.length > 0) {
                            for (char ch : runes) if (ch >= 32) inputBuffer.append(ch);
                        } else if (key.length() == 1 && key.charAt(0) >= 32) {
                            inputBuffer.append(key.charAt(0));
                        }
                        updateAtMenu();
                    }
                    yield UpdateResult.from(this);
                }
            };
        }

        // Enter sends a message or slash command
        if (key.equals("enter")) {
            if (inputBuffer.isEmpty()) return UpdateResult.from(this);
            if (streaming) {
                savePartialResponse();
            }
            String text = inputBuffer.toString().trim();
            if (text.startsWith("/")) {
                String[] parts = text.substring(1).split("\\s+", 2);
                String cmdName = parts[0];
                String cmdArgs = parts.length > 1 ? parts[1] : "";
                var cmd = cmdRegistry.find(cmdName);
                if (cmd.isPresent()) {
                    inputBuffer.setLength(0);
                    return executeSlashCommand(cmd.get(), cmdArgs);
                } else {
                    inputBuffer.setLength(0);
                    chatMessages.add(new ChatMessage("error",
                            "Unknown command: /" + cmdName + " — type /help to see available commands"));
                    return UpdateResult.from(this);
                }
            }
            return sendUserMessage();
        }

        // History navigation (up/down when not streaming)
        if (!streaming && (key.equals("up") || key.equals("down"))) {
            var entries = historyStore.getEntries();
            if (!entries.isEmpty()) {
                if (key.equals("up")) {
                    if (historyIndex < 0) {
                        historyDraft = inputBuffer.toString();
                        historyIndex = entries.size() - 1;
                    } else if (historyIndex > 0) {
                        historyIndex--;
                    }
                    inputBuffer.setLength(0);
                    inputBuffer.append(entries.get(historyIndex));
                } else {
                    if (historyIndex >= 0) {
                        historyIndex++;
                        if (historyIndex >= entries.size()) {
                            historyIndex = -1;
                            inputBuffer.setLength(0);
                            inputBuffer.append(historyDraft);
                        } else {
                            inputBuffer.setLength(0);
                            inputBuffer.append(entries.get(historyIndex));
                        }
                    }
                }
            }
            return UpdateResult.from(this);
        }

        // Backspace (DEL 0x7F on Linux/macOS, BS 0x08 aka ctrl+h on Windows)
        if (key.equals("backspace") || key.equals("ctrl+h")) {
            if (!inputBuffer.isEmpty()) {
                inputBuffer.deleteCharAt(inputBuffer.length() - 1);
                updateSlashMenu();
            }
            return UpdateResult.from(this);
        }

        // Space
        if (key.equals("space") || key.equals(" ")) {
            inputBuffer.append(' ');
            return UpdateResult.from(this);
        }

        // Tab
        if (key.equals("tab")) {
            inputBuffer.append("    ");
            return UpdateResult.from(this);
        }

        // Regular character input — use runes() for Unicode support (Chinese, etc.)
        char[] runes = kpm.runes();
        if (runes != null && runes.length > 0) {
            for (char ch : runes) {
                if (ch >= 32) {
                    inputBuffer.append(ch);
                }
            }
            if (inputBuffer.length() == 1 && inputBuffer.charAt(0) == '/') {
                updateSlashMenu();
            } else if (slashMenuOpen) {
                updateSlashMenu();
            }
            // Check for @ trigger
            String text = inputBuffer.toString();
            int atIdx = text.lastIndexOf('@');
            if (atIdx >= 0 && !text.substring(atIdx).contains(" ")) {
                updateAtMenu();
            }
            return UpdateResult.from(this);
        }

        // Fallback: single printable key string (ASCII)
        if (key.length() == 1 && key.charAt(0) >= 32) {
            inputBuffer.append(key.charAt(0));
            if (key.charAt(0) == '/' && inputBuffer.length() == 1) {
                updateSlashMenu();
            } else if (slashMenuOpen) {
                updateSlashMenu();
            }
            if (key.charAt(0) == '@') updateAtMenu();
            return UpdateResult.from(this);
        }

        return UpdateResult.from(this);
    }

    private void updateSlashMenu() {
        String text = inputBuffer.toString();
        if (text.startsWith("/") && !text.contains(" ")) {
            String prefix = text.substring(1);
            slashMatches = cmdRegistry.search(prefix);
            slashMenuOpen = !slashMatches.isEmpty();
            slashCursor = 0;
        } else {
            slashMenuOpen = false;
        }
    }

    private void updateAtMenu() {
        String text = inputBuffer.toString();
        int atIdx = text.lastIndexOf('@');
        if (atIdx < 0) { atMenuOpen = false; return; }
        String prefix = text.substring(atIdx + 1);
        if (prefix.contains(" ")) { atMenuOpen = false; return; }

        var skipDirs = Set.of(".git", "node_modules", ".venv", "__pycache__", ".codepilot", "build", ".gradle");
        var matches = new ArrayList<String>();
        try {
            var dir = Path.of(System.getProperty("user.dir"));
            try (var stream = java.nio.file.Files.list(dir)) {
                stream.filter(p -> {
                    String name = p.getFileName().toString();
                    if (name.startsWith(".") && prefix.isEmpty()) return false;
                    if (skipDirs.contains(name)) return false;
                    return prefix.isEmpty() || name.toLowerCase().startsWith(prefix.toLowerCase());
                }).sorted().limit(10).forEach(p -> matches.add(p.getFileName().toString()));
            }
        } catch (Exception ignored) {}

        atMatches = matches;
        atMenuOpen = !matches.isEmpty();
        atCursor = 0;
    }

    private static final Set<String> AT_SKIP_DIRS = Set.of(
            ".git", "node_modules", ".venv", "__pycache__", ".codepilot", "build", ".gradle");

    private UpdateResult<CodePilotModel> executeSlashCommand(com.codepilot.command.Command cmd, String args) {
        return switch (cmd.type()) {
            case LOCAL -> {
                var ctx = buildCommandContext(args);
                String output = cmdRegistry.execute(cmd.name(), ctx);
                if (output != null && !output.isEmpty()) {
                    chatMessages.add(new ChatMessage("system", output));
                }
                yield UpdateResult.from(this);
            }
            case LOCAL_UI -> {
                switch (cmd.name()) {
                    case "clear" -> {
                        chatMessages.clear();
                        conversation = new ConversationManager();
                    }
                    case "compact" -> {
                        if (agent != null) {
                            try {
                                var schemas = agent.getRegistry() != null
                                        ? agent.getRegistry().getAllSchemas(agent.getProtocol())
                                        : java.util.List.<java.util.Map<String, Object>>of();
                                String msg = com.codepilot.compact.ContextCompactor.forceCompact(
                                        conversation, client, selectedProvider.resolvedContextWindow(),
                                        System.getProperty("user.dir"), null,
                                        agent.getRecoveryState(), schemas);
                                recordSessionEvent(com.codepilot.session.event.EventTypes.COMPACTION_ENDED,
                                        false, Map.of("message", msg, "manual", true));
                                chatMessages.add(new ChatMessage("system", "⟳ " + msg));
                            } catch (Exception e) {
                                chatMessages.add(new ChatMessage("error", "Compact failed: " + safeError(e)));
                            }
                        }
                    }
                    case "plan" -> {
                        if (permChecker != null) {
                            prePlanMode = permChecker.getMode();
                            permChecker.setMode(PermissionMode.PLAN);
                            String planPath = PlanFile.getOrCreatePlanPath(
                                    System.getProperty("user.dir"));
                            chatMessages.add(new ChatMessage("system",
                                    "Entered Plan mode. Plan file: %s\nExplore the codebase and design your approach."
                                            .formatted(planPath)));
                        }
                    }
                    case "resume" -> {
                        resumeSessions = SessionManager.listSessions(System.getProperty("user.dir"));
                        resumeFiltered = new ArrayList<>(resumeSessions);
                        resumeCursor = 0;
                        resumeSearch = "";
                        state = AppState.RESUME;
                    }
                    case "rewind" -> {
                        if (fileHistory == null || !fileHistory.hasSnapshots()) {
                            chatMessages.add(new ChatMessage("system", "No checkpoints to rewind to."));
                        } else {
                            rewindSnapshots = fileHistory.getSnapshots();
                            rewindCursor = rewindSnapshots.size() - 1;
                            rewindPhase = 0;
                            rewindOptionCursor = 0;
                            rewindDialog = true;
                        }
                    }
                }
                yield UpdateResult.from(this);
            }
            case PROMPT -> {
                boolean isSkill = cmd.description() != null && cmd.description().endsWith("[skill]");
                String prompt = cmdRegistry.execute(cmd.name(), buildCommandContext(args));

                String displayText = "/" + cmd.name();
                if (args != null && !args.isEmpty()) displayText += " " + args;
                chatMessages.add(new ChatMessage("user", displayText));
                recordUserMessage(displayText);
                userHasSentMessage = true;

                if (prompt != null && !prompt.isBlank()) {
                    if (!isSkill) {
                        conversation.addUserMessage(prompt);
                    }
                }
                if (!isSkill && args != null && !args.isEmpty()) {
                    conversation.addUserMessage(args);
                }

                streaming = true;
                currentTurnHadOutput = false;
                currentTurnFailed = false;
                streamBuf.setLength(0);
                thinkingVerb = SpinnerVerbs.random();
                thinkingStartMs = System.currentTimeMillis();

                fireHook(HookEngine.EventName.TURN_START, null, null);

                try {
                    agentQueue = agent.run(conversation);
                    if (askUserTool != null) askUserTool.setEventQueue(agentQueue);
                } catch (Exception e) {
                    streaming = false;
                    chatMessages.add(new ChatMessage("error", "Agent error: " + safeError(e)));
                    yield UpdateResult.from(this);
                }

                var pollCmd = Command.tick(POLL_INTERVAL, t -> new AgentEventMessage());
                if (isSkill) {
                    String loadedLine = Styles.system.render(
                        "  skill(" + cmd.name() + ")\n  Successfully loaded skill");
                    yield UpdateResult.from(this, Command.batch(Command.println(loadedLine), pollCmd));
                }
                yield UpdateResult.from(this, pollCmd);
            }
        };
    }

    private com.codepilot.command.CommandContext buildCommandContext(String args) {
        String workDir = System.getProperty("user.dir");
        String model = selectedProvider != null ? selectedProvider.getModel() : "unknown";
        return new com.codepilot.command.CommandContext(
                args,
                workDir,
                model,
                () -> permChecker != null ? permChecker.getMode().name().toLowerCase() : "default",
                () -> registry != null ? registry.listTools().size() : 0,
                () -> new int[]{totalInput, totalOutput},
                this::memoryContents,
                () -> { throw new UnsupportedOperationException("bulk memory clear is not supported"); },
                () -> sessionId != null ? "Session: " + sessionId : "No active session",
                () -> skillExecution != null
                        ? skillExecution.list().stream().map(s -> s.name() + "@" + s.version()).toList()
                        : java.util.List.of(),
                () -> mcpServerInfo,
                () -> agent == null ? "No active profile" : "Profile: " + agent.getProfile().id()
                        + "\nPermission: " + agent.getProfile().permissionMode()
                        + "\nAllowed tools: " + (agent.getProfile().allowedTools().isEmpty()
                        ? "inherited" : agent.getProfile().allowedTools())
                        + "\nDenied tools: " + agent.getProfile().deniedTools(),
                () -> {
                    if (profileRuntime == null) return "Plugin runtime unavailable";
                    return com.codepilot.command.PluginStatusFormatter.format(profileRuntime.pluginViews());
                }
        );
    }

    private java.util.List<String> memoryContents() {
        if (profileRuntime == null) return java.util.List.of();
        try {
            return profileRuntime.memoryV2().inspect(new com.codepilot.memory.v2.api.MemoryFilter(
                    "", java.util.Set.of(), java.util.Set.of(com.codepilot.memory.v2.api.MemoryStatus.ACTIVE),
                    java.util.Set.of(), 10_000, "")).items().stream()
                    .map(com.codepilot.memory.v2.api.MemoryRecord::content).toList();
        } catch (Exception failure) {
            return java.util.List.of();
        }
    }

    private UpdateResult<CodePilotModel> sendUserMessage() {
        String userText = inputBuffer.toString().trim();
        inputBuffer.setLength(0);
        userScrolled = false;
        scrollOffset = 0;

        if (userText.isEmpty()) {
            return UpdateResult.from(this);
        }

        chatMessages.add(new ChatMessage("user", userText));
        userHasSentMessage = true;
        conversation.addUserMessage(userText);
        recordUserMessage(userText);
        historyStore.append(userText);
        historyIndex = -1;

        if (agent != null && !mcpInstructions.isEmpty() && !mcpInstructionsOk) {
            agent.enqueueContextSection("mcp.instructions", 250, mcpInstructions);
            mcpInstructionsOk = true;
        }

        if (agent == null) {
            chatMessages.add(new ChatMessage("error", "No agent configured."));
            return UpdateResult.from(this);
        }

        streaming = true;
        currentTurnHadOutput = false;
        currentTurnFailed = false;
        streamBuf.setLength(0);
        thinkingVerb = SpinnerVerbs.random();
        thinkingStartMs = System.currentTimeMillis();

        fireHook(HookEngine.EventName.TURN_START, null, null);

        try {
            agentQueue = agent.run(conversation);
            if (askUserTool != null) askUserTool.setEventQueue(agentQueue);
        } catch (Exception e) {
            streaming = false;
            chatMessages.add(new ChatMessage("error", "Agent error: " + safeError(e)));
            return UpdateResult.from(this);
        }

        Command pollCmd = Command.tick(POLL_INTERVAL, t -> new AgentEventMessage());
        return UpdateResult.from(this, pollCmd);
    }

    // ────────────────────────────────────────────────────────────────────
    // Streaming event processing
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleAgentEvents() {
        drainSubAgentProgress();

        if (agentQueue == null) return UpdateResult.from(this);

        var events = new ArrayList<AgentEvent>();
        agentQueue.drainTo(events);

        boolean loopDone = false;

        for (var event : events) {
            switch (event) {
                case AgentEvent.StreamText e -> {
                    streamBuf.append(e.text());
                    if (e.text() != null && !e.text().isEmpty()) currentTurnHadOutput = true;
                }
                case AgentEvent.ThinkingText e -> {}
                case AgentEvent.ThinkingComplete e -> {}
                case AgentEvent.ToolUseEvent e -> {
                    boolean found = false;
                    for (int i = 0; i < toolBlocks.size(); i++) {
                        if (toolBlocks.get(i).toolName().equals(e.toolName())
                                && toolBlocks.get(i).args() == null) {
                            toolBlocks.set(i, new ChatMessage.ToolBlockInfo(
                                    e.toolName(), e.args(), null, false, 0, false, true));
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        toolBlocks.add(new ChatMessage.ToolBlockInfo(
                                e.toolName(), e.args(), null, false, 0, false, true));
                    }
                }
                case AgentEvent.ToolResultEvent e -> {
                    for (int i = 0; i < toolBlocks.size(); i++) {
                        var tb = toolBlocks.get(i);
                        if (tb.toolName().equals(e.toolName()) && tb.loading()) {
                            toolBlocks.set(i, new ChatMessage.ToolBlockInfo(
                                    e.toolName(), tb.args(), e.output(), e.isError(),
                                    e.elapsed(), true, false));
                            break;
                        }
                    }
                }
                case AgentEvent.ToolBatchMetricsEvent e -> { }
                case AgentEvent.TurnComplete e -> {
                    if (!streamBuf.isEmpty()) {
                        chatMessages.add(new ChatMessage("assistant", streamBuf.toString()));
                        streamBuf.setLength(0);
                    }
                    commitToolBlocks();
                }
                case AgentEvent.LoopComplete e -> {
                    loopDone = true;
                    if (!streamBuf.isEmpty()) {
                        chatMessages.add(new ChatMessage("assistant", streamBuf.toString()));
                        streamBuf.setLength(0);
                    }
                    commitToolBlocks();
                    double totalTime = (System.currentTimeMillis() - thinkingStartMs) / 1000.0;
                    if (!currentTurnFailed && currentTurnHadOutput) {
                        chatMessages.add(new ChatMessage("thinking",
                                "完成，用时 %.1f 秒".formatted(totalTime)));
                    } else if (!currentTurnFailed) {
                        chatMessages.add(new ChatMessage("error",
                                "本轮没有收到模型文本输出，请检查模型名称、接口地址和网络连接。"));
                    }
                    fireHook(HookEngine.EventName.TURN_END, null, null);
                }
                case AgentEvent.UsageEvent e -> {
                    totalInput = e.inputTokens();
                    totalOutput = e.outputTokens();
                }
                case AgentEvent.ErrorEvent e -> {
                    currentTurnFailed = true;
                    chatMessages.add(new ChatMessage("error", e.message()));
                }
                case AgentEvent.CompactEvent e ->
                        chatMessages.add(new ChatMessage("system", "⟳ " + e.message()));
                case AgentEvent.RetryEvent e -> {
                    String msg = "↻ Retrying: " + e.reason();
                    if (e.waitMs() > 0) msg += " (waiting %dms)".formatted(e.waitMs());
                    chatMessages.add(new ChatMessage("system", msg));
                }
                case AgentEvent.PermissionRequestEvent e -> {
                    recordSessionEvent(com.codepilot.session.event.EventTypes.PERMISSION_REQUESTED,
                            false, Map.of("tool", e.toolName(), "description", e.description()));
                    permDialog = true;
                    permToolName = e.toolName();
                    permDesc = e.description();
                    permCursor = 0;
                    pendingPermission = e.future();
                }
                case AgentEvent.AskUserRequestEvent e -> {
                    askUserDialogState.activate(e.questions());
                    askUserFuture = e.future();
                }
            }
        }

        if (!userScrolled) {
            scrollOffset = 0;
        }

        if (loopDone) {
            streaming = false;
            agentQueue = null;
            drainTaskNotifications();
            if (permChecker != null && permChecker.getMode() == PermissionMode.PLAN) {
                planApprovalDialog.activate();
            }
            if (teamManager != null) {
                var mailboxPoll = Command.tick(Duration.ofSeconds(2), t -> new MailboxPollMessage());
                return UpdateResult.from(this, mailboxPoll);
            }
            return UpdateResult.from(this);
        }

        Command pollCmd = Command.tick(POLL_INTERVAL, t -> new AgentEventMessage());
        return UpdateResult.from(this, pollCmd);
    }

    private void fireHook(HookEngine.EventName event, String toolName, Map<String, Object> args) {
        if (hookEngine == null) return;
        var ctx = new HookEngine.HookContext(event, toolName, args, null, null, null);
        hookEngine.runHooks(ctx);
    }

    // ────────────────────────────────────────────────────────────────────
    // Tool block management
    // ────────────────────────────────────────────────────────────────────

    private static final Set<String> COLLAPSIBLE_TOOLS = Set.of(
            "ReadFile", "Glob", "Grep", "ToolSearch");

    private static boolean isCollapsibleTool(String name) {
        return COLLAPSIBLE_TOOLS.contains(name);
    }

    private void commitToolBlocks() {
        if (toolBlocks.isEmpty()) return;

        var visibleTools = new ArrayList<ChatMessage.ToolBlockInfo>();
        var collapsedTools = new ArrayList<ChatMessage.ToolBlockInfo>();

        for (var tb : toolBlocks) {
            if ("Agent".equals(tb.toolName()) && activeSubAgent != null) {
                if (!activeSubAgent.done) {
                    activeSubAgent.done = true;
                    activeSubAgent.toolCount = activeSubAgent.toolUses.size();
                    double total = 0;
                    for (var tu : activeSubAgent.toolUses) total += tu.elapsed();
                    activeSubAgent.totalTime = total;
                }
                var msg = new ChatMessage("sub_agent", null);
                msg.subAgentBlock = activeSubAgent;
                msg.expanded = false;
                chatMessages.add(msg);
                activeSubAgent = null;
            } else if (isCollapsibleTool(tb.toolName())) {
                collapsedTools.add(tb);
            } else {
                visibleTools.add(tb);
            }
        }

        for (var tb : visibleTools) {
            chatMessages.add(new ChatMessage("tool_visible",
                    renderToolBlockText(tb), List.of(tb)));
        }

        if (!collapsedTools.isEmpty()) {
            var msg = new ChatMessage("tool_collapsed", null, new ArrayList<>(collapsedTools));
            msg.expanded = false;
            chatMessages.add(msg);
        }

        toolBlocks.clear();
    }

    private void savePartialResponse() {
        if (agent != null) agent.cancel();
        if (!streamBuf.isEmpty()) {
            chatMessages.add(new ChatMessage("assistant", streamBuf.toString()));
            conversation.addAssistantMessage(streamBuf.toString());
            streamBuf.setLength(0);
        }
        commitToolBlocks();
        chatMessages.add(new ChatMessage("system", "(response interrupted)"));
        streaming = false;
        agentQueue = null;
        userScrolled = false;
        scrollOffset = 0;
    }

    private static String renderToolBlockText(ChatMessage.ToolBlockInfo tb) {
        String title = formatToolTitle(tb.toolName(),
                tb.args() != null ? tb.args() : Map.of());
        if (tb.isError()) {
            return "✗ %s (%.1fs)".formatted(title, tb.elapsed());
        }
        return "✓ %s (%.1fs)".formatted(title, tb.elapsed());
    }

    private static String renderToolGroupSummary(List<ChatMessage.ToolBlockInfo> tools) {
        double totalElapsed = 0;
        int errors = 0;
        for (var tb : tools) {
            totalElapsed += tb.elapsed();
            if (tb.isError()) errors++;
        }
        if (errors > 0) {
            return "● Done (%d tool uses · %d errors · %.1fs)".formatted(
                    tools.size(), errors, totalElapsed);
        }
        return "● Done (%d tool uses · %.1fs)".formatted(tools.size(), totalElapsed);
    }

    private String renderToolBlock(ChatMessage.ToolBlockInfo tb) {
        String title = formatToolTitle(tb.toolName(),
                tb.args() != null ? tb.args() : Map.of());
        if (tb.loading()) {
            return Styles.toolRunning.render("  ● %s …".formatted(title));
        }
        if (tb.isError()) {
            return Styles.toolError.render("  ✗ %s — error (%.1fs)".formatted(title, tb.elapsed()));
        }
        return Styles.toolDone.render("  ✓ %s (%.1fs)".formatted(title, tb.elapsed()));
    }

    // ────────────────────────────────────────────────────────────────────
    // Sub-agent display
    // ────────────────────────────────────────────────────────────────────

    private void handleSubAgentProgress(SubAgentProgress progress) {
        String eventType = progress.done()
                ? com.codepilot.session.event.EventTypes.SUBAGENT_COMPLETED
                : com.codepilot.session.event.EventTypes.SUBAGENT_STATUS;
        recordSessionEvent(eventType, false, Map.of(
                "subagent_id", progress.description(),
                "agent_type", progress.agentType(),
                "status", progress.done() ? "completed" : "running",
                "tool_count", progress.toolCount(),
                "total_time_ms", Math.round(progress.totalTime() * 1000)));
        subAgentProgressQueue.add(progress);
        if (program != null) {
            program.send(new AgentEventMessage());
        }
    }

    private void drainSubAgentProgress() {
        SubAgentProgress progress;
        while ((progress = subAgentProgressQueue.poll()) != null) {
            if (progress.done()) {
                if (activeSubAgent != null) {
                    activeSubAgent.done = true;
                    activeSubAgent.toolCount = progress.toolCount();
                    activeSubAgent.totalTime = progress.totalTime();
                }
            } else {
                if (activeSubAgent == null || activeSubAgent.done) {
                    activeSubAgent = new ChatMessage.SubAgentBlockState();
                    activeSubAgent.desc = progress.description();
                    activeSubAgent.agentType = progress.agentType();
                }
                if (progress.toolName() != null) {
                    activeSubAgent.toolUses.add(new ChatMessage.ToolBlockInfo(
                            progress.toolName(), Map.of(), progress.toolOutput(),
                            progress.toolError(), 0, false, false));
                }
            }
        }
    }

    private String renderSubAgentBlock(ChatMessage.SubAgentBlockState sab, boolean expanded) {
        var sb = new StringBuilder();
        String label = sab.agentType != null && !sab.agentType.isEmpty()
                ? sab.agentType.substring(0, 1).toUpperCase() + sab.agentType.substring(1)
                : "Agent";
        sb.append(Styles.aiMarker.render("● %s(%s)".formatted(label, sab.desc)));
        sb.append("\n");

        if (sab.done) {
            if (expanded) {
                for (var tu : sab.toolUses) {
                    String title = formatToolTitle(tu.toolName(),
                            tu.args() != null ? tu.args() : Map.of());
                    String line = "     %s (%.1fs)".formatted(title, tu.elapsed());
                    sb.append(tu.isError()
                            ? Styles.toolError.render(line)
                            : Styles.toolDone.render(line));
                    sb.append("\n");
                }
            } else {
                sb.append(Styles.toolDone.render("  ⎿  Done (%d tool uses · %.1fs)".formatted(
                        sab.toolCount, sab.totalTime)));
                sb.append(Styles.toolDetail.render("  (ctrl+o to expand)"));
                sb.append("\n");
            }
        } else {
            int n = sab.toolUses.size();
            if (n > 0) {
                var last = sab.toolUses.get(n - 1);
                sb.append(Styles.toolDone.render("  ⎿  %s".formatted(
                        formatToolTitle(last.toolName(),
                                last.args() != null ? last.args() : Map.of()))));
                sb.append("\n");
            }
            if (n > 1) {
                sb.append(Styles.toolDetail.render("     … +%d tool uses (ctrl+o to expand)".formatted(n - 1)));
                sb.append("\n");
            }
            sb.append(Styles.toolDetail.render("     Running…"));
            sb.append("\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    // ────────────────────────────────────────────────────────────────────
    // Teammate spinner tree
    // ────────────────────────────────────────────────────────────────────

    private String renderTeammateTree() {
        var progressList = teamManager.getAllTeammateProgress();
        if (progressList.isEmpty()) return "";

        var sb = new StringBuilder();
        sb.append("\n");
        // Leader line
        sb.append("  ┌─ ").append(Styles.cyan("team-lead"))
          .append(": ").append(Styles.dim(thinkingVerb + "…"));
        if (totalInput + totalOutput > 0) {
            sb.append(Styles.dim(" · " + TeammateProgress.formatTokens(totalInput + totalOutput) + " tokens"));
        }
        sb.append("\n");

        // Teammate lines
        for (int i = 0; i < progressList.size(); i++) {
            var p = progressList.get(i);
            boolean isLast = (i == progressList.size() - 1);
            String connector = isLast ? "  └─ " : "  ├─ ";

            sb.append(connector).append(Styles.cyan("@" + p.getName())).append(": ");

            switch (p.getStatus()) {
                case "completed" -> sb.append(Styles.green("completed"));
                case "failed" -> sb.append(Styles.red("failed"));
                case "stopped" -> sb.append(Styles.yellow("stopped"));
                case "idle" -> sb.append(Styles.dim("idle"));
                default -> sb.append(Styles.dim(p.getActivitySummary() + "..."));
            }

            sb.append(Styles.dim(" · " + p.getToolUseCount() + " tools · "
                    + TeammateProgress.formatTokens(p.getTokenCount()) + " tokens"));
            sb.append("\n");
        }

        return sb.toString();
    }

    // ────────────────────────────────────────────────────────────────────
    // Plan approval
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handlePlanApprovalKey(KeyPressMessage kpm) {
        var result = planApprovalDialog.handleKey(kpm.key());
        if (result == null) return UpdateResult.from(this);

        switch (result.type()) {
            case YOLO -> {
                if (permChecker != null) permChecker.setMode(PermissionMode.BYPASS);
                chatMessages.add(new ChatMessage("system",
                        "Plan approved. Entered YOLO mode (all operations auto-approved)."));
                PlanFile.resetPlanPath();
            }
            case MANUAL -> {
                if (permChecker != null) {
                    var restoreMode = prePlanMode != null ? prePlanMode : PermissionMode.DEFAULT;
                    permChecker.setMode(restoreMode);
                }
                chatMessages.add(new ChatMessage("system",
                        "Plan approved. Each edit will require your confirmation."));
                PlanFile.resetPlanPath();
            }
            case FEEDBACK -> {
                String feedback = result.feedback();
                inputBuffer.setLength(0);
                inputBuffer.append(feedback);
                return sendUserMessage();
            }
            case CANCEL -> {}
        }
        return UpdateResult.from(this);
    }

    // ────────────────────────────────────────────────────────────────────
    // Task notifications
    // ────────────────────────────────────────────────────────────────────

    private void drainTaskNotifications() {
        if (subAgentTaskManager == null) return;
        var notifications = subAgentTaskManager.drainNotifications();
        for (var n : notifications) {
            chatMessages.add(new ChatMessage("system",
                    "Task %s: %s (%s)".formatted(n.taskId(), n.name(), n.status())));
        }
    }

    private static String formatToolTitle(String toolName, Map<String, Object> args) {
        if (args == null || args.isEmpty()) return toolName;
        return switch (toolName) {
            case "ReadFile" -> {
                var p = args.get("file_path");
                yield "Read " + (p != null ? Path.of(p.toString()).getFileName() : toolName);
            }
            case "WriteFile" -> {
                var p = args.get("file_path");
                var content = args.get("content");
                String name = p != null ? Path.of(p.toString()).getFileName().toString() : "file";
                int lines = content instanceof String s ? s.split("\n", -1).length : 0;
                yield lines > 0 ? "Write %s (%d lines)".formatted(name, lines) : "Write " + name;
            }
            case "EditFile" -> {
                var p = args.get("file_path");
                yield "Edit " + (p != null ? Path.of(p.toString()).getFileName() : toolName);
            }
            case "Bash" -> {
                var cmd = args.get("command");
                if (cmd == null) yield toolName;
                String s = cmd.toString();
                yield s.length() > 50 ? "Bash: " + s.substring(0, 47) + "…" : "Bash: " + s;
            }
            case "Glob" -> "Glob: " + args.getOrDefault("pattern", "");
            case "Grep" -> "Grep: " + args.getOrDefault("pattern", "");
            default -> toolName;
        };
    }

    // ────────────────────────────────────────────────────────────────────
    // Resume screen
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleResumeKey(KeyPressMessage kpm) {
        String key = kpm.key();
        return switch (key) {
            case "up", "k" -> { if (resumeCursor > 0) resumeCursor--; yield UpdateResult.from(this); }
            case "down", "j" -> { if (resumeCursor < resumeFiltered.size() - 1) resumeCursor++; yield UpdateResult.from(this); }
            case "escape" -> { state = AppState.CHAT; yield UpdateResult.from(this); }
            case "enter" -> {
                if (!resumeFiltered.isEmpty()) {
                    var session = resumeFiltered.get(resumeCursor);
                    String workDir = System.getProperty("user.dir");
                    try {
                        boolean canonical = com.codepilot.session.event.SessionEventRepository
                                .isCanonical(workDir, session.id());
                        var events = com.codepilot.session.event.SessionEventRepository
                                .read(workDir, session.id());
                        var rebuilt = com.codepilot.session.event.projection.ModelHistoryProjection
                                .project(events);
                        var transcript = com.codepilot.session.event.projection.TranscriptProjection
                                .project(events);
                        var recovery = com.codepilot.session.event.projection.RecoveryProjection
                                .project(events);

                        closeSessionEventStore();
                        sessionId = session.id();
                        if (canonical) {
                            sessionRecorder = profileRuntime.openSession(sessionId, true);
                        } else {
                            sessionRecorder = profileRuntime.openSession(sessionId, false);
                            var seedRecorder = sessionRecorder;
                            seedRecorder.sessionStarted(new com.codepilot.session.event.SessionHeader(
                                    1, Path.of(workDir).toAbsolutePath().normalize().toString(),
                                    System.currentTimeMillis(), "legacy:" + sessionId, null, true));
                            for (var event : events) {
                                if (!com.codepilot.session.event.EventTypes.SESSION_STARTED.equals(event.type())
                                        && !com.codepilot.session.event.EventTypes.SESSION_ENDED.equals(event.type())) {
                                    sessionRecorder.log().append(
                                            event.type(), event.ignorable(), event.data());
                                }
                            }
                        }
                        sessionRecorder.sessionResumed(session.id(), !canonical);
                        sessionRecorder.flush();

                        conversation = rebuilt;
                        chatMessages.clear();
                        for (var entry : transcript) {
                            if ("user".equals(entry.role()) || "assistant".equals(entry.role())) {
                                chatMessages.add(new ChatMessage(entry.role(), entry.content()));
                            }
                        }
                        chatMessages.add(new ChatMessage("system",
                                "Resumed %s session %s (%d visible events)".formatted(
                                        canonical ? "canonical" : "legacy-lossy",
                                        session.id(), transcript.size())));

                        if (agent != null) {
                            agent.setSessionId(sessionId);
                            agent.setSessionRecorder(sessionRecorder);
                            for (var active : recovery.activeSkillStates().values()) {
                                if (!active.body().isBlank()) {
                                    agent.restoreSkill(active.name(), active.body(), active.allowedTools());
                                }
                            }
                        }
                        fileHistory = new com.codepilot.filehistory.FileHistory(workDir, sessionId);
                        if (agent != null) agent.setFileHistory(fileHistory);
                    } catch (Exception e) {
                        chatMessages.add(new ChatMessage("error",
                                "Resume failed for " + session.id() + ": " + safeError(e)));
                    }
                }
                state = AppState.CHAT;
                yield UpdateResult.from(this);
            }
            case "backspace", "ctrl+h" -> {
                if (!resumeSearch.isEmpty()) {
                    resumeSearch = resumeSearch.substring(0, resumeSearch.length() - 1);
                    filterResumeSessions();
                }
                yield UpdateResult.from(this);
            }
            default -> {
                char[] runes = kpm.runes();
                if (runes != null && runes.length > 0) {
                    for (char ch : runes) if (ch >= 32) resumeSearch += ch;
                    filterResumeSessions();
                }
                yield UpdateResult.from(this);
            }
        };
    }

    private void filterResumeSessions() {
        if (resumeSearch.isEmpty()) {
            resumeFiltered = new ArrayList<>(resumeSessions);
        } else {
            String lower = resumeSearch.toLowerCase();
            resumeFiltered = resumeSessions.stream()
                    .filter(s -> s.firstMessage().toLowerCase().contains(lower)
                            || s.id().contains(lower))
                    .toList();
        }
        resumeCursor = 0;
    }

    private String viewResume() {
        var sb = new StringBuilder();
        sb.append(renderBanner());
        sb.append("\n\n");
        sb.append(Styles.selectLabel.render("  Resume a Session"));
        sb.append("\n");
        if (!resumeSearch.isEmpty()) {
            sb.append(Styles.statusBar.render("  Search: " + resumeSearch + "█"));
            sb.append("\n");
        }
        sb.append("\n");

        if (resumeFiltered.isEmpty()) {
            sb.append(Styles.statusBar.render("  No sessions found."));
            sb.append("\n");
        } else {
            int start = Math.max(0, resumeCursor - 5);
            int end = Math.min(resumeFiltered.size(), start + 12);
            for (int i = start; i < end; i++) {
                var s = resumeFiltered.get(i);
                String marker = i == resumeCursor ? " ❯ " : "   ";
                var style = i == resumeCursor ? Styles.selectedItem : Styles.normalItem;
                String preview = s.firstMessage().length() > 50
                        ? s.firstMessage().substring(0, 47) + "..."
                        : s.firstMessage();
                String meta = "%s · %d msgs".formatted(s.id(), s.messageCount());
                sb.append(style.render(marker + preview));
                sb.append("\n");
                sb.append(Styles.statusBar.render("     " + meta));
                sb.append("\n");
            }
        }

        sb.append("\n");
        sb.append(Styles.statusBar.render("  j/k to move · enter to resume · escape to cancel · type to search"));
        sb.append("\n");
        return sb.toString();
    }

    // ────────────────────────────────────────────────────────────────────
    // Permission dialog
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handlePermDialogKey(KeyPressMessage kpm) {
        String key = kpm.key();
        return switch (key) {
            case "up", "k" -> { if (permCursor > 0) permCursor--; yield UpdateResult.from(this); }
            case "down", "j" -> { if (permCursor < 2) permCursor++; yield UpdateResult.from(this); }
            case "enter" -> {
                var response = switch (permCursor) {
                    case 0 -> PermissionResponse.ALLOW;
                    case 1 -> PermissionResponse.ALLOW_ALWAYS;
                    default -> PermissionResponse.DENY;
                };
                recordSessionEvent(com.codepilot.session.event.EventTypes.PERMISSION_RESOLVED,
                        false, Map.of("tool", permToolName == null ? "" : permToolName,
                                "decision", response.name()));
                if (pendingPermission != null) pendingPermission.complete(response);
                permDialog = false;
                pendingPermission = null;
                yield UpdateResult.from(this);
            }
            case "escape" -> {
                recordSessionEvent(com.codepilot.session.event.EventTypes.PERMISSION_RESOLVED,
                        false, Map.of("tool", permToolName == null ? "" : permToolName,
                                "decision", PermissionResponse.DENY.name()));
                if (pendingPermission != null) pendingPermission.complete(PermissionResponse.DENY);
                permDialog = false;
                pendingPermission = null;
                yield UpdateResult.from(this);
            }
            default -> UpdateResult.from(this);
        };
    }

    // ────────────────────────────────────────────────────────────────────
    // Rewind dialog
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleRewindKey(KeyPressMessage kpm) {
        String key = kpm.key();
        if (rewindPhase == 0) {
            return switch (key) {
                case "escape" -> { rewindDialog = false; yield UpdateResult.from(this); }
                case "up", "k" -> { if (rewindCursor > 0) rewindCursor--; yield UpdateResult.from(this); }
                case "down", "j" -> { if (rewindCursor < rewindSnapshots.size() - 1) rewindCursor++; yield UpdateResult.from(this); }
                case "enter" -> { rewindPhase = 1; rewindOptionCursor = 0; yield UpdateResult.from(this); }
                default -> UpdateResult.from(this);
            };
        }
        // Phase 1: option selection
        return switch (key) {
            case "escape" -> { rewindPhase = 0; yield UpdateResult.from(this); }
            case "up", "k" -> { if (rewindOptionCursor > 0) rewindOptionCursor--; yield UpdateResult.from(this); }
            case "down", "j" -> { if (rewindOptionCursor < REWIND_OPTIONS.length - 1) rewindOptionCursor++; yield UpdateResult.from(this); }
            case "enter" -> executeRewindOption();
            default -> UpdateResult.from(this);
        };
    }

    private UpdateResult<CodePilotModel> executeRewindOption() {
        var snap = rewindSnapshots.get(rewindCursor);
        switch (rewindOptionCursor) {
            case 0 -> { // Restore code and conversation
                var changed = fileHistory.rewind(rewindCursor);
                conversation.truncateTo(snap.messageIndex());
                chatMessages.clear();
                chatMessages.add(new ChatMessage("system",
                        "⟲ Rewound to checkpoint %d. Restored %d file(s) and conversation.".formatted(
                                rewindCursor + 1, changed.size())));
            }
            case 1 -> { // Restore conversation only
                conversation.truncateTo(snap.messageIndex());
                chatMessages.clear();
                chatMessages.add(new ChatMessage("system",
                        "⟲ Rewound conversation to checkpoint %d. Files unchanged.".formatted(rewindCursor + 1)));
            }
            case 2 -> { // Restore code only
                var changed = fileHistory.rewind(rewindCursor);
                chatMessages.add(new ChatMessage("system",
                        "⟲ Restored %d file(s) to checkpoint %d. Conversation unchanged.".formatted(
                                changed.size(), rewindCursor + 1)));
            }
            case 3 -> { // Never mind
                rewindDialog = false;
                rewindPhase = 0;
                return UpdateResult.from(this);
            }
        }
        rewindDialog = false;
        rewindPhase = 0;
        return UpdateResult.from(this);
    }

    // ────────────────────────────────────────────────────────────────────
    // AskUser dialog
    // ────────────────────────────────────────────────────────────────────

    private UpdateResult<CodePilotModel> handleAskUserDialogKey(KeyPressMessage kpm) {
        var result = askUserDialogState.handleKey(kpm.key());
        if (result != null) {
            if (askUserFuture != null) {
                askUserFuture.complete(result);
                askUserFuture = null;
            }
        }
        return UpdateResult.from(this);
    }

    // ────────────────────────────────────────────────────────────────────
    // Chat view rendering
    // ────────────────────────────────────────────────────────────────────

    private String viewChat() {
        var sb = new StringBuilder();
        boolean hasMessages = !chatMessages.isEmpty() || streaming;

        if (!hasMessages || !userHasSentMessage) {
            sb.append(renderBanner());
            sb.append("\n\n");
        }

        // ── Messages (with scroll support) ──────────────────────────────
        int startIdx = 0;
        int endIdx = chatMessages.size();
        if (scrollOffset > 0) {
            endIdx = Math.max(0, chatMessages.size() - scrollOffset);
            startIdx = Math.max(0, endIdx - Math.max(height - 8, 5));
        }

        for (int idx = startIdx; idx < endIdx; idx++) {
            var msg = chatMessages.get(idx);
            switch (msg.role) {
                case "user" -> {
                    appendTerminalLine(sb, Styles.prompt.render("❯ ")
                            + Styles.userText.render(msg.content));
                    sb.append('\n');
                }
                case "assistant" -> {
                    sb.append(Styles.aiMarker.render("● "));
                    sb.append(MarkdownRenderer.render(msg.content, Math.max(width - 2, 20)));
                    sb.append("\n");
                }
                case "thinking" -> {
                    if (msg.content != null) {
                        String preview = msg.content.length() > 80
                                ? msg.content.substring(0, 77) + "..."
                                : msg.content;
                        appendTerminalLine(sb, Styles.toolDetail.render("  " + preview));
                    }
                }
                case "tool" -> appendTerminalLine(sb,
                        Styles.toolRunning.render("  " + msg.content));
                case "tool_visible" -> {
                    String rendered;
                    if (msg.content != null && msg.content.startsWith("✗")) {
                        rendered = Styles.toolError.render("  " + msg.content);
                    } else {
                        rendered = Styles.toolDone.render("  " + msg.content);
                    }
                    appendTerminalLine(sb, rendered);
                }
                case "tool_collapsed" -> {
                    if (msg.toolGroup != null) {
                        if (msg.expanded) {
                            for (var tb : msg.toolGroup) {
                                sb.append("  ");
                                String text = renderToolBlockText(tb);
                                sb.append(tb.isError()
                                        ? Styles.toolError.render(text)
                                        : Styles.toolDone.render(text));
                                sb.append("\n");
                            }
                        } else {
                            sb.append(Styles.toolDone.render("  " + renderToolGroupSummary(msg.toolGroup)));
                            sb.append(Styles.toolDetail.render("  (ctrl+o to expand)"));
                            sb.append("\n");
                        }
                    }
                }
                case "tool_group" -> {
                    if (msg.expanded && msg.toolGroup != null) {
                        for (var tb : msg.toolGroup) {
                            sb.append("  ");
                            String text = renderToolBlockText(tb);
                            sb.append(tb.isError()
                                    ? Styles.toolError.render(text)
                                    : Styles.toolDone.render(text));
                            sb.append("\n");
                        }
                    } else if (msg.toolGroup != null) {
                        sb.append(Styles.toolDone.render("  " + renderToolGroupSummary(msg.toolGroup)));
                        sb.append(Styles.toolDetail.render("  (ctrl+o to expand)"));
                        sb.append("\n");
                    }
                }
                case "sub_agent" -> {
                    if (msg.subAgentBlock != null) {
                        sb.append(renderSubAgentBlock(msg.subAgentBlock, msg.expanded));
                    }
                }
                case "system" -> appendTerminalLine(sb,
                        Styles.system.render("  " + msg.content));
                case "error" -> appendTerminalLine(sb,
                        Styles.error.render("  ✖ " + msg.content));
                default -> appendTerminalLine(sb, "  " + msg.content);
            }
        }

        // ── Active tool blocks (in progress) ────────────────────────────
        for (var tb : toolBlocks) {
            if ("Agent".equals(tb.toolName()) && activeSubAgent != null) {
                continue;
            }
            sb.append(renderToolBlock(tb));
            sb.append("\n");
        }

        // ── Active sub-agent (in progress) ──────────────────────────────
        if (activeSubAgent != null && !activeSubAgent.done) {
            sb.append(renderSubAgentBlock(activeSubAgent, false));
        }

        // ── Streaming buffer (in-progress text) ─────────────────────────
        if (streaming && !streamBuf.isEmpty()) {
            sb.append(Styles.aiMarker.render("● "));
            sb.append(MarkdownRenderer.render(streamBuf.toString(), Math.max(width - 2, 20)));
        }

        // ── Persistent spinner (runs until LoopComplete) ─────────────────
        if (streaming) {
            double elapsed = (System.currentTimeMillis() - thinkingStartMs) / 1000.0;
            String frame = SPINNER_FRAMES[spinnerFrame % SPINNER_FRAMES.length];
            sb.append(Styles.thinking.render("  %s %s…  (%.0fs)".formatted(frame, thinkingVerb, elapsed)));
            sb.append("\n");
            // ── Teammate spinner tree (shown below lead spinner) ──────
            sb.append(renderTeammateTree());
        }

        // ── Permission dialog overlay ────────────────────────────────────
        if (permDialog) {
            sb.append("\n");
            sb.append(Styles.permBorder.render("  ┌─ Permission Required ─────────────────┐"));
            sb.append("\n");
            sb.append(Styles.permBorder.render("  │ "));
            sb.append(permToolName);
            sb.append("\n");
            sb.append(Styles.permDim.render("  │ " + permDesc));
            sb.append("\n");
            sb.append(Styles.permBorder.render("  │"));
            sb.append("\n");
            String[] options = {"Yes", "Yes, don't ask again", "No"};
            for (int i = 0; i < options.length; i++) {
                String marker = i == permCursor ? " ❯ " : "   ";
                var style = i == permCursor ? Styles.selectedItem : Styles.normalItem;
                sb.append(style.render("  │" + marker + options[i]));
                sb.append("\n");
            }
            sb.append(Styles.permBorder.render("  └─────────────────────────────────────────┘"));
            sb.append("\n");
        }

        // ── Rewind dialog overlay ────────────────────────────────────────
        if (rewindDialog && rewindSnapshots != null) {
            sb.append("\n");
            sb.append(Styles.selectedItem.render("  ⟲ Rewind to checkpoint"));
            sb.append("\n\n");

            if (rewindPhase == 0) {
                int maxVisible = 8;
                int start = Math.max(0, rewindCursor - maxVisible + 1);
                int end = Math.min(start + maxVisible, rewindSnapshots.size());
                for (int i = start; i < end; i++) {
                    var snap = rewindSnapshots.get(i);
                    String marker = i == rewindCursor ? " ❯ " : "   ";
                    var style = i == rewindCursor ? Styles.selectedItem : Styles.normalItem;
                    String label = snap.userText();
                    if (label.length() > 50) label = label.substring(0, 50) + "…";
                    long secs = java.time.Duration.between(snap.timestamp(), java.time.Instant.now()).getSeconds();
                    sb.append(style.render("%s[%d] %s (%ds ago, %d file(s))".formatted(
                            marker, i + 1, label, secs, snap.backups().size())));
                    sb.append("\n");
                }
                sb.append("\n");
                sb.append(Styles.normalItem.render("  ↑/↓ navigate · enter select · esc cancel"));
            } else {
                var snap = rewindSnapshots.get(rewindCursor);
                String label = snap.userText();
                if (label.length() > 50) label = label.substring(0, 50) + "…";
                long secs = java.time.Duration.between(snap.timestamp(), java.time.Instant.now()).getSeconds();
                sb.append(Styles.normalItem.render("  Selected: [%d] %s (%ds ago, %d file(s))".formatted(
                        rewindCursor + 1, label, secs, snap.backups().size())));
                sb.append("\n\n");
                for (int i = 0; i < REWIND_OPTIONS.length; i++) {
                    String marker = i == rewindOptionCursor ? " ❯ " : "   ";
                    var style = i == rewindOptionCursor ? Styles.selectedItem : Styles.normalItem;
                    sb.append(style.render(marker + REWIND_OPTIONS[i]));
                    sb.append("\n");
                }
                sb.append("\n");
                sb.append(Styles.normalItem.render("  ↑/↓ navigate · enter select · esc back"));
            }
            sb.append("\n");
        }

        // ── AskUser dialog overlay ───────────────────────────────────────
        if (askUserDialogState.isActive()) {
            sb.append("\n");
            sb.append(askUserDialogState.render(width));
        }

        // ── Plan approval dialog overlay ─────────────────────────────────
        if (planApprovalDialog.isActive()) {
            sb.append("\n");
            sb.append(planApprovalDialog.render());
        }

        // ── Separator ───────────────────────────────────────────────────
        String sep = "─".repeat(Math.max(width - 2, 20));
        sb.append(Styles.separator.render(sep));
        sb.append("\n");

        // ── Input area ──────────────────────────────────────────────────
        if (streaming) {
            // Input disabled during streaming; spinner is in chat content above
        } else {
            if (inputBuffer.isEmpty()) {
                sb.append(Styles.prompt.render("❯ "));
                String placeholder = runtimeUiState == RuntimeUiState.FAILED
                        ? "初始化失败，请检查上方错误信息"
                        : runtimeUiState == RuntimeUiState.READY
                                ? "输入消息，按 Enter 发送"
                                : "正在初始化运行时...";
                sb.append(Styles.placeholder.render(placeholder));
                sb.append("\n");
            } else {
                String[] inputLines = inputBuffer.toString().split("\n", -1);
                for (int i = 0; i < inputLines.length; i++) {
                    if (i == 0) {
                        sb.append(Styles.prompt.render("❯ "));
                    } else {
                        sb.append("  ");
                    }
                    sb.append(inputLines[i]);
                    if (i == inputLines.length - 1) sb.append("█");
                    sb.append("\n");
                }
            }
        }
        if (streaming) sb.append("\n");

        // ── Slash menu (below input) ─────────────────────────────────────
        if (slashMenuOpen && !slashMatches.isEmpty()) {
            for (int i = 0; i < slashMatches.size() && i < 8; i++) {
                var cmd = slashMatches.get(i);
                String marker = i == slashCursor ? " ❯ " : "   ";
                var style = i == slashCursor ? Styles.selectedItem : Styles.normalItem;
                sb.append(style.render(marker + "/" + cmd.name() + " — " + cmd.description()));
                sb.append("\n");
            }
        }

        // ── @ file menu (below input) ────────────────────────────────────
        if (atMenuOpen && !atMatches.isEmpty()) {
            for (int i = 0; i < atMatches.size() && i < 8; i++) {
                String marker = i == atCursor ? " ❯ " : "   ";
                var style = i == atCursor ? Styles.selectedItem : Styles.normalItem;
                sb.append(style.render(marker + "@" + atMatches.get(i)));
                sb.append("\n");
            }
        }

        // ── Status bar ──────────────────────────────────────────────────
        sb.append(Styles.separator.render("─".repeat(Math.max(width, 20))));
        sb.append("\n");

        String modeStr;
        var modeStyle = Styles.modeDefault;
        if (permChecker != null) {
            var mode = permChecker.getMode();
            modeStr = switch (mode) {
                case DEFAULT -> "default";
                case ACCEPT_EDITS -> "accept-edits";
                case PLAN -> "plan";
                case BYPASS -> "YOLO";
            };
            modeStyle = switch (mode) {
                case DEFAULT -> Styles.modeDefault;
                case ACCEPT_EDITS -> Styles.modeAcceptEdits;
                case PLAN -> Styles.modePlan;
                case BYPASS -> Styles.modeBypass;
            };
        } else {
            modeStr = "default";
        }

        String runtimeLabel = switch (runtimeUiState) {
            case SELECTING -> "选择模型";
            case STARTING -> "初始化中";
            case READY -> "就绪";
            case FAILED -> "初始化失败";
        };
        String runtimeIndicator = switch (runtimeUiState) {
            case SELECTING, STARTING -> Styles.yellow("● " + runtimeLabel);
            case READY -> Styles.green("● " + runtimeLabel);
            case FAILED -> Styles.red("● " + runtimeLabel);
        };
        String left = "  " + runtimeIndicator + Styles.statusItem.render(" · ")
                + modeStyle.render(modeStr);
        if (permChecker != null && permChecker.getMode() != PermissionMode.DEFAULT) {
            left += Styles.toolDetail.render(" (shift+tab)");
        }

        // Active teammates indicator
        long activeTeammates = teamManager.getAllTeammateProgress().stream()
                .filter(p -> "running".equals(p.getStatus()))
                .count();
        String teammateStr = "";
        if (activeTeammates > 0) {
            teammateStr = " · " + activeTeammates + " teammate" + (activeTeammates > 1 ? "s" : "");
            left += Styles.cyan(teammateStr);
        }

        int leftLen = TerminalText.cellWidth("  ● " + runtimeLabel + " · " + modeStr)
                + (permChecker != null
                && permChecker.getMode() != PermissionMode.DEFAULT ? 12 : 0)
                + teammateStr.length();
        String mcpStatus = mcpConnecting ? "MCP connecting… " : "";
        int safeWidth = Math.max(width - 1, 1);
        int modelBudget = Math.max(safeWidth - leftLen - TerminalText.cellWidth(mcpStatus) - 1, 0);
        String modelStr = selectedProvider != null
                ? TerminalText.truncateMiddle(selectedProvider.getModel(), modelBudget) : "";
        var rightParts = new StringBuilder();
        if (mcpConnecting) rightParts.append(Styles.modePlan.render(mcpStatus));
        if (!modelStr.isEmpty()) rightParts.append(Styles.statusItem.render(modelStr));

        int rightLen = TerminalText.cellWidth(mcpStatus) + TerminalText.cellWidth(modelStr);
        int gap = Math.max(safeWidth - leftLen - rightLen, 1);
        sb.append(left);
        sb.append(" ".repeat(gap));
        sb.append(rightParts);
        sb.append("\n");

        return sb.toString();
    }

    private void appendTerminalLine(StringBuilder output, String rendered) {
        for (String line : TerminalText.wrapAnsi(rendered, Math.max(width - 1, 20))) {
            output.append(line).append('\n');
        }
    }

    static String fitToViewport(String rendered, int terminalHeight) {
        if (rendered == null || rendered.isEmpty() || terminalHeight <= 0) return rendered;
        String[] lines = rendered.replace("\r", "").split("\n", -1);
        if (lines.length <= terminalHeight) return rendered;
        int visibleLines = terminalHeight;
        int start = Math.max(lines.length - visibleLines, 0);
        var result = new StringBuilder("\033[0m");
        result.append(Styles.statusItem.render("  ↑ 更早内容可用 PgUp 查看")).append('\n');
        start = Math.min(start + 1, lines.length);
        for (int index = start; index < lines.length; index++) {
            result.append(lines[index]);
            if (index < lines.length - 1) result.append('\n');
        }
        return result.toString();
    }

    private void recordUserMessage(String content) {
        if (sessionRecorder == null) return;
        try {
            sessionRecorder.userMessage(content);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to record user message", e);
        }
    }

    private void recordSessionEvent(String type, boolean ignorable, Map<String, ?> data) {
        if (sessionRecorder == null) return;
        try {
            sessionRecorder.record(type, ignorable, data);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to record session event " + type, e);
        }
    }

    private void endAndCloseSession(String reason) {
        if (sessionRecorder != null) {
            try {
                sessionRecorder.sessionEnded(reason);
            } catch (Exception e) {
                if (chatMessages != null) {
                    chatMessages.add(new ChatMessage("error", "Session close event failed: " + safeError(e)));
                }
            }
        }
        closeBackgroundThreads();
        closeSessionEventStore();
        closePluginRuntime();
    }

    private void closeSessionEventStore() {
        if (sessionRecorder != null && profileRuntime != null && sessionId != null) {
            try {
                profileRuntime.closeSession(sessionId);
            } catch (Exception e) {
                if (chatMessages != null) {
                    chatMessages.add(new ChatMessage("error", "Session flush failed: " + safeError(e)));
                }
            }
        }
        sessionRecorder = null;
    }

    private void closePluginRuntime() {
        if (profileRuntime != null) {
            try { profileRuntime.close(); }
            catch (Exception e) {
                if (chatMessages != null) chatMessages.add(new ChatMessage("error", "Plugin shutdown failed: " + safeError(e)));
            }
        }
        profileRuntime = null;
    }

    private static String safeError(Throwable failure) {
        String summary = com.codepilot.security.SensitiveText.error(failure);
        Throwable root = failure;
        int depth = 0;
        while (root != null && root.getCause() != null && root.getCause() != root && depth++ < 8) {
            root = root.getCause();
        }
        if (root == null || root == failure) return summary;
        String cause = com.codepilot.security.SensitiveText.error(root);
        if (cause.isBlank() || cause.equals(summary)) return summary;
        return com.codepilot.security.SensitiveText.limited(summary + "；根因：" + cause);
    }

    private Thread startBackgroundThread(String name, Runnable task) {
        return backgroundTasks.start(name, task);
    }

    private void closeBackgroundThreads() {
        try { backgroundTasks.close(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        backgroundTasks = new com.codepilot.runtime.lifecycle.BackgroundTaskScope(
                Duration.ofSeconds(2));
    }
}
