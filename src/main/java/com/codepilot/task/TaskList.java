// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.task;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Manages a named list of tasks persisted as JSON under
 * {@code .codepilot/tasks/<listId>.json}.
 * <p>
 * Each mutation reloads the file, applies the change, and writes it back so
 * that concurrent processes sharing the same store see consistent data.
 * All public methods are {@code synchronized} to guard the in-process path.
 */
public class TaskList {

    public enum Status {
        PENDING("pending"),
        IN_PROGRESS("in_progress"),
        COMPLETED("completed");

        private final String value;

        Status(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        public static Status fromString(String s) {
            for (Status st : values()) {
                if (st.value.equals(s)) {
                    return st;
                }
            }
            throw new IllegalArgumentException("unknown status: " + s);
        }
    }

    public static class Task {
        private String id;
        private String subject;
        private String description;
        private String activeForm;

        private String status = Status.PENDING.value();
        private String owner;
        private List<String> blocks = new ArrayList<>();
        private List<String> blockedBy = new ArrayList<>();
        private Map<String, Object> metadata = new LinkedHashMap<>();

        // Jackson needs a no-arg constructor
        public Task() {}

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }

        public String getSubject() { return subject; }
        public void setSubject(String subject) { this.subject = subject; }

        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public String getActiveForm() { return activeForm; }
        public void setActiveForm(String activeForm) { this.activeForm = activeForm; }

        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }

        public String getOwner() { return owner; }
        public void setOwner(String owner) { this.owner = owner; }

        public List<String> getBlocks() { return blocks; }
        public void setBlocks(List<String> blocks) { this.blocks = blocks; }

        public List<String> getBlockedBy() { return blockedBy; }
        public void setBlockedBy(List<String> blockedBy) { this.blockedBy = blockedBy; }

        public Map<String, Object> getMetadata() { return metadata; }
        public void setMetadata(Map<String, Object> metadata) { this.metadata = metadata; }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final SecureRandom RNG = new SecureRandom();
    private static final Map<Path, ReentrantLock> LOCAL_LOCKS = new ConcurrentHashMap<>();

    private final String listId;
    private final Path storePath;
    private final Path lockPath;

    public TaskList(String listId, String workDir) {
        this.listId = listId;
        this.storePath = Path.of(workDir, ".codepilot", "tasks", listId + ".json");
        this.lockPath = storePath.resolveSibling(listId + ".lock").toAbsolutePath().normalize();
    }

    public String getListId() {
        return listId;
    }

    // ---- CRUD ----

    /**
     * Creates a new task and persists the list.
     */
    public synchronized Task create(String subject, String description, String activeForm,
                                    Map<String, Object> metadata) {
        return withExclusiveLock(() -> {
            List<Task> tasks = load();
            Task task = new Task();
            task.id = generateId();
            task.subject = subject;
            task.description = description;
            task.activeForm = activeForm;
            task.status = Status.PENDING.value();
            task.blocks = new ArrayList<>();
            task.blockedBy = new ArrayList<>();
            task.metadata = metadata != null ? new LinkedHashMap<>(metadata) : new LinkedHashMap<>();
            tasks.add(task);
            save(tasks);
            return task;
        });
    }

    /**
     * Returns a task by its ID, or empty if not found.
     */
    public synchronized Optional<Task> get(String id) {
        return load().stream()
                .filter(t -> t.id.equals(id))
                .findFirst();
    }

    /**
     * Lists all visible (non-internal) tasks.
     */
    public synchronized List<Task> list() {
        List<Task> visible = new ArrayList<>();
        for (Task t : load()) {
            if (t.metadata != null && t.metadata.containsKey("_internal")) {
                continue;
            }
            visible.add(t);
        }
        return visible;
    }

    /**
     * Updates fields on an existing task. Returns the updated task and the list
     * of changed field names, or empty if the task was not found.
     *
     * @param id      the task ID to update
     * @param updates a map of field names to new values (same keys as the Go
     *                implementation: subject, description, activeForm, status,
     *                owner, addBlocks, addBlockedBy, metadata)
     * @return a {@link UpdateResult} containing the task and changed fields,
     *         or {@code Optional.empty()} when the task is not found
     */
    @SuppressWarnings("unchecked")
    public synchronized Optional<UpdateResult> update(String id, Map<String, Object> updates) {
        return withExclusiveLock(() -> updateLocked(id, updates));
    }

    private Optional<UpdateResult> updateLocked(String id, Map<String, Object> updates) {
        List<Task> tasks = load();

        Task target = null;
        for (Task t : tasks) {
            if (t.id.equals(id)) {
                target = t;
                break;
            }
        }
        if (target == null) {
            return Optional.empty();
        }

        // Special case: status == "deleted" means remove the task entirely
        Object statusVal = updates.get("status");
        if (statusVal instanceof String s && "deleted".equals(s)) {
            tasks.removeIf(t -> t.id.equals(id));
            for (Task task : tasks) {
                if (task.blocks != null) task.blocks.removeIf(id::equals);
                if (task.blockedBy != null) task.blockedBy.removeIf(id::equals);
            }
            save(tasks);
            return Optional.of(new UpdateResult(target, List.of("deleted")));
        }

        List<String> changed = new ArrayList<>();

        if (updates.containsKey("subject")) {
            String v = asString(updates.get("subject"));
            if (v != null && !v.equals(target.subject)) {
                target.subject = v;
                changed.add("subject");
            }
        }
        if (updates.containsKey("description")) {
            String v = asString(updates.get("description"));
            if (v != null && !v.equals(target.description)) {
                target.description = v;
                changed.add("description");
            }
        }
        if (updates.containsKey("activeForm")) {
            String v = asString(updates.get("activeForm"));
            if (v != null && !v.equals(target.activeForm)) {
                target.activeForm = v;
                changed.add("activeForm");
            }
        }
        if (updates.containsKey("status")) {
            String v = asString(updates.get("status"));
            if (v != null && !v.equals(target.status)) {
                target.status = v;
                changed.add("status");
            }
        }
        if (updates.containsKey("owner")) {
            String v = asString(updates.get("owner"));
            if (v != null && !v.equals(target.owner)) {
                target.owner = v;
                changed.add("owner");
            }
        }
        if (updates.containsKey("addBlocks")) {
            List<String> ids = toStringList(updates.get("addBlocks"));
            if (!ids.isEmpty()) {
                requireKnownDependencies(tasks, target.id, ids);
                var existing = new LinkedHashSet<>(target.blocks == null ? List.of() : target.blocks);
                for (String b : ids) {
                    existing.add(b);
                    Task blocked = findTask(tasks, b);
                    var reverse = new LinkedHashSet<>(blocked.blockedBy == null ? List.of() : blocked.blockedBy);
                    reverse.add(target.id);
                    blocked.blockedBy = new ArrayList<>(reverse);
                }
                target.blocks = new ArrayList<>(existing);
                changed.add("blocks");
            }
        }
        if (updates.containsKey("addBlockedBy")) {
            List<String> ids = toStringList(updates.get("addBlockedBy"));
            if (!ids.isEmpty()) {
                requireKnownDependencies(tasks, target.id, ids);
                var existing = new LinkedHashSet<>(target.blockedBy == null ? List.of() : target.blockedBy);
                for (String b : ids) {
                    existing.add(b);
                    Task blocker = findTask(tasks, b);
                    var reverse = new LinkedHashSet<>(blocker.blocks == null ? List.of() : blocker.blocks);
                    reverse.add(target.id);
                    blocker.blocks = new ArrayList<>(reverse);
                }
                target.blockedBy = new ArrayList<>(existing);
                changed.add("blockedBy");
            }
        }
        if (updates.containsKey("metadata")) {
            Object raw = updates.get("metadata");
            if (raw instanceof Map<?, ?> m) {
                if (target.metadata == null) {
                    target.metadata = new LinkedHashMap<>();
                }
                for (var entry : m.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    if (entry.getValue() == null) {
                        target.metadata.remove(key);
                    } else {
                        target.metadata.put(key, entry.getValue());
                    }
                }
                changed.add("metadata");
            }
        }

        if (!changed.isEmpty()) {
            validateAcyclic(tasks);
            save(tasks);
        }

        return Optional.of(new UpdateResult(target, changed));
    }

    /**
     * Atomically claims the first pending task whose dependencies are all
     * completed. The file lock makes the claim exclusive across TaskList
     * instances and teammate processes sharing the same task file.
     */
    public Optional<Task> claimNextReady(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("owner is required");
        }
        return withExclusiveLock(() -> {
            List<Task> tasks = load();
            Map<String, Task> byId = new LinkedHashMap<>();
            for (Task task : tasks) byId.put(task.id, task);
            for (Task task : tasks) {
                if (!Status.PENDING.value().equals(task.status)) continue;
                if (task.owner != null && !task.owner.isBlank()) continue;
                if (!dependenciesCompleted(task, byId)) continue;
                task.owner = owner;
                task.status = Status.IN_PROGRESS.value();
                save(tasks);
                return Optional.of(task);
            }
            return Optional.empty();
        });
    }

    /** Returns currently claimable tasks without changing their state. */
    public synchronized List<Task> readyTasks() {
        List<Task> tasks = load();
        Map<String, Task> byId = new LinkedHashMap<>();
        for (Task task : tasks) byId.put(task.id, task);
        return tasks.stream()
                .filter(task -> Status.PENDING.value().equals(task.status))
                .filter(task -> task.owner == null || task.owner.isBlank())
                .filter(task -> dependenciesCompleted(task, byId))
                .toList();
    }

    /**
     * Result of an {@link #update} call.
     */
    public record UpdateResult(Task task, List<String> changed) {}

    // ---- persistence ----

    private List<Task> load() {
        try {
            if (!Files.exists(storePath)) {
                return new ArrayList<>();
            }
            byte[] data = Files.readAllBytes(storePath);
            if (data.length == 0) {
                return new ArrayList<>();
            }
            return MAPPER.readValue(data, new TypeReference<List<Task>>() {});
        } catch (IOException e) {
            // Corrupted or unreadable file — start fresh
            return new ArrayList<>();
        }
    }

    private void save(List<Task> tasks) {
        Path temp = null;
        try {
            Files.createDirectories(storePath.getParent());
            temp = Files.createTempFile(storePath.getParent(), listId + "-", ".tmp");
            MAPPER.writeValue(temp.toFile(), tasks);
            try {
                Files.move(temp, storePath, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, storePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to save task list to " + storePath, e);
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
            }
        }
    }

    private <T> T withExclusiveLock(java.util.function.Supplier<T> action) {
        ReentrantLock localLock = LOCAL_LOCKS.computeIfAbsent(lockPath, ignored -> new ReentrantLock());
        localLock.lock();
        try {
            Files.createDirectories(lockPath.getParent());
            try (FileChannel channel = FileChannel.open(lockPath,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var ignored = channel.lock()) {
                return action.get();
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to lock task list " + storePath, e);
        } finally {
            localLock.unlock();
        }
    }

    private static boolean dependenciesCompleted(Task task, Map<String, Task> byId) {
        if (task.blockedBy == null || task.blockedBy.isEmpty()) return true;
        for (String dependencyId : task.blockedBy) {
            Task dependency = byId.get(dependencyId);
            if (dependency == null || !Status.COMPLETED.value().equals(dependency.status)) {
                return false;
            }
        }
        return true;
    }

    private static void requireKnownDependencies(List<Task> tasks, String taskId, List<String> ids) {
        for (String id : ids) {
            if (taskId.equals(id)) {
                throw new IllegalArgumentException("task cannot depend on itself: " + taskId);
            }
            if (findTask(tasks, id) == null) {
                throw new IllegalArgumentException("unknown dependency task: " + id);
            }
        }
    }

    private static Task findTask(List<Task> tasks, String id) {
        for (Task task : tasks) if (task.id.equals(id)) return task;
        return null;
    }

    private static void validateAcyclic(List<Task> tasks) {
        Map<String, Task> byId = new LinkedHashMap<>();
        for (Task task : tasks) byId.put(task.id, task);
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (Task task : tasks) visit(task, byId, visiting, visited);
    }

    private static void visit(Task task, Map<String, Task> byId,
                              Set<String> visiting, Set<String> visited) {
        if (visited.contains(task.id)) return;
        if (!visiting.add(task.id)) {
            throw new IllegalArgumentException("task dependency cycle detected at " + task.id);
        }
        if (task.blockedBy != null) {
            for (String dependencyId : task.blockedBy) {
                Task dependency = byId.get(dependencyId);
                if (dependency == null) {
                    throw new IllegalArgumentException("unknown dependency task: " + dependencyId);
                }
                visit(dependency, byId, visiting, visited);
            }
        }
        visiting.remove(task.id);
        visited.add(task.id);
    }

    // ---- helpers ----

    private static String generateId() {
        byte[] bytes = new byte[4];
        RNG.nextBytes(bytes);
        var sb = new StringBuilder("t");
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String asString(Object v) {
        return v instanceof String s ? s : null;
    }

    @SuppressWarnings("unchecked")
    private static List<String> toStringList(Object v) {
        if (v instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof String s) {
                    result.add(s);
                }
            }
            return result;
        }
        return List.of();
    }
}
