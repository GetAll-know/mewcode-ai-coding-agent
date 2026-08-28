package com.codepilot.evolution.governance;

import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Tombstone-first deletion and auditable retention cleanup. */
public final class SessionDataGovernance {
    private final Path sessionsDirectory;
    private final SessionTombstoneStore tombstones;
    private final Path auditPath;
    private final Clock clock;
    private final java.util.concurrent.CopyOnWriteArrayList<DeletionListener> deletionListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    public SessionDataGovernance(Path sessionsDirectory,SessionTombstoneStore tombstones,Path auditPath){
        this(sessionsDirectory,tombstones,auditPath,Clock.systemUTC());
    }
    public SessionDataGovernance(Path sessionsDirectory,SessionTombstoneStore tombstones,Path auditPath,Clock clock){
        this.sessionsDirectory=Objects.requireNonNull(sessionsDirectory,"sessionsDirectory");
        this.tombstones=Objects.requireNonNull(tombstones,"tombstones");
        this.auditPath=Objects.requireNonNull(auditPath,"auditPath");
        this.clock=Objects.requireNonNull(clock,"clock");
    }
    public synchronized boolean deleteSession(String sessionId,String actor,String reason) throws Exception {
        boolean created=tombstones.markDeleted(sessionId,actor,reason);
        for (DeletionListener listener : deletionListeners) listener.deleted(sessionId,actor,reason);
        Path event=safeEventPath(sessionId);
        boolean removed=Files.deleteIfExists(event);
        audit("delete",sessionId,false,removed,actor,reason);
        return created||removed;
    }
    public AutoCloseable registerDeletionListener(DeletionListener listener) {
        Objects.requireNonNull(listener, "listener");
        deletionListeners.add(listener);
        return () -> deletionListeners.remove(listener);
    }
    @FunctionalInterface public interface DeletionListener {
        void deleted(String sessionId, String actor, String reason) throws Exception;
    }
    public synchronized List<String> cleanup(int retentionDays,boolean dryRun,String actor) throws Exception {
        if(retentionDays<1) throw new IllegalArgumentException("retentionDays must be positive");
        if(!Files.isDirectory(sessionsDirectory)) return List.of();
        Instant cutoff=clock.instant().minus(Duration.ofDays(retentionDays));
        var expired=new ArrayList<String>();
        try(var paths=Files.list(sessionsDirectory)){
            for(Path path:paths.filter(p->p.getFileName().toString().endsWith(".events.jsonl")).toList()){
                if(Files.getLastModifiedTime(path).toInstant().isAfter(cutoff)) continue;
                String file=path.getFileName().toString();
                String id=file.substring(0,file.length()-".events.jsonl".length()); expired.add(id);
                if(!dryRun) deleteSession(id,actor,"retention-expired");
                else audit("retention",id,true,false,actor,"retention-expired");
            }
        }
        return List.copyOf(expired);
    }
    private Path safeEventPath(String id){
        if(id==null||!id.matches("[A-Za-z0-9._-]+")) throw new IllegalArgumentException("invalid session id");
        Path result=sessionsDirectory.resolve(id+".events.jsonl").normalize();
        if(!result.startsWith(sessionsDirectory.toAbsolutePath().normalize())&&!result.toAbsolutePath().normalize().startsWith(sessionsDirectory.toAbsolutePath().normalize())) throw new IllegalArgumentException("session path escape");
        return result;
    }
    private void audit(String action,String id,boolean dryRun,boolean removed,String actor,String reason)throws Exception{
        if(auditPath.getParent()!=null)Files.createDirectories(auditPath.getParent());
        String line="%d\t%s\t%s\tdryRun=%s\tremoved=%s\tactor=%s\treason=%s%n".formatted(
                clock.millis(),action,id,dryRun,removed,sanitize(actor),sanitize(reason));
        Files.writeString(auditPath,line,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }
    private static String sanitize(String value){return value==null?"":value.replaceAll("[\\r\\n\\t]"," ");}
}
