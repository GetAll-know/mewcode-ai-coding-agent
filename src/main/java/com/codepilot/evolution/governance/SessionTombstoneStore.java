package com.codepilot.evolution.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;

/** Append-only deletion markers prevent event replay from resurrecting a session. */
public final class SessionTombstoneStore {
    private static final ObjectMapper MAPPER=new ObjectMapper();
    private final Path path;
    private final Set<String> sessions=new LinkedHashSet<>();
    public SessionTombstoneStore(Path path) throws Exception {
        this.path=Objects.requireNonNull(path,"path");
        if(Files.isRegularFile(path)) for(String line:Files.readAllLines(path)) if(!line.isBlank()) {
            Tombstone value=MAPPER.readValue(line,Tombstone.class); sessions.add(value.sessionId());
        }
    }
    public synchronized boolean markDeleted(String sessionId,String actor,String reason) throws Exception {
        requireId(sessionId); if(sessions.contains(sessionId)) return false;
        Tombstone value=new Tombstone(sessionId,System.currentTimeMillis(),safe(actor),safe(reason));
        if(path.getParent()!=null) Files.createDirectories(path.getParent());
        Files.writeString(path,MAPPER.writeValueAsString(value)+System.lineSeparator(),StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        sessions.add(sessionId); return true;
    }
    public synchronized boolean contains(String sessionId){ return sessions.contains(sessionId); }
    public synchronized Set<String> sessionIds(){ return Set.copyOf(sessions); }
    private static void requireId(String id){ if(id==null||id.isBlank()) throw new IllegalArgumentException("session id is required"); }
    private static String safe(String value){ return value==null?"":value; }
    public record Tombstone(String sessionId,long deletedAtMillis,String actor,String reason){ public Tombstone{requireId(sessionId);actor=safe(actor);reason=safe(reason);} }
}
