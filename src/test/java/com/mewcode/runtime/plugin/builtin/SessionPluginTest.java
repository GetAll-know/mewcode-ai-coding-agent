package com.mewcode.runtime.plugin.builtin;

import com.mewcode.runtime.plugin.CapabilityManifest;
import com.mewcode.runtime.plugin.DetachMode;
import com.mewcode.runtime.plugin.DynamicPluginManager;
import com.mewcode.runtime.plugin.MewCodePlugin;
import com.mewcode.runtime.plugin.PluginContext;
import com.mewcode.runtime.plugin.PluginDescriptor;
import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.Registration;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.runtime.spi.SessionFactory;
import com.mewcode.session.event.SessionEnded;
import com.mewcode.session.event.SessionEventRepository;
import com.mewcode.session.event.SessionHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionPluginTest {
    @TempDir Path temp;

    @Test
    void ownsOneRecorderPerSessionPublishesDurableEndAndClosesIdempotently()
            throws Exception {
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var scope = ServiceScope.global("session-test");
        var manager = new PluginManager(services, events, scope);
        var ended = new ArrayList<SessionEnded>();
        events.subscribe(SessionEnded.class, ended::add);
        manager.mountAll(List.of(new SessionPlugin(temp.toString())));
        var factory = services.findSingleton(scope, SessionFactory.class).orElseThrow();

        var first = factory.open("session-a", false);
        var same = factory.open("session-a", false);
        first.sessionStarted(new SessionHeader(1, temp.toString(), 1, "", null, false));
        same.userMessage("hello");
        same.sessionEnded("completed");

        assertEquals(1, ended.size());
        assertTrue(SessionEventRepository.read(temp.toString(), "session-a").stream()
                .anyMatch(event -> "session/ended".equals(event.type())));
        factory.close("session-a");
        factory.close("session-a");
        manager.close();
        manager.close();
    }

    @Test
    void recoversExistingSessionWithoutDuplicatingItsEvents() throws Exception {
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("session-recovery");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        manager.mountAll(List.of(new SessionPlugin(temp.toString())));
        var factory = services.findSingleton(scope, SessionFactory.class).orElseThrow();
        var recorder = factory.open("session-b", false);
        recorder.sessionStarted(new SessionHeader(1, temp.toString(), 1, "", null, false));
        recorder.userMessage("before restart");
        factory.close("session-b");

        var recovered = factory.open("session-b", true);

        assertEquals(2, recovered.log().events().size());
        recovered.sessionResumed("session-b", false);
        assertEquals(3, recovered.log().events().size());
        manager.close();
    }

    @Test
    void dynamicDetachRevokesSessionCapabilityWithoutDeletingSessionEvents() throws Exception {
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("session-detach");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        manager.mountAll(List.of(new SessionPlugin(temp.toString())));
        var factory = services.findSingleton(scope, SessionFactory.class).orElseThrow();
        var recorder = factory.open("durable-session", false);
        recorder.sessionStarted(new SessionHeader(1, temp.toString(), 1, "", null, false));
        recorder.userMessage("preserve this event");
        recorder.flush();
        Path eventPath = SessionEventRepository.eventPath(temp.toString(), "durable-session");

        manager.dynamicPlugins().detach("session", DetachMode.CASCADE);

        assertFalse(services.findSingleton(scope, SessionFactory.class).isPresent());
        assertTrue(Files.isRegularFile(eventPath));
        assertEquals(2, SessionEventRepository.read(temp.toString(), "durable-session").size());
        assertEquals("preserve this event", SessionEventRepository
                .read(temp.toString(), "durable-session").getLast()
                .data().path("content").asText());
        Path relocated = eventPath.resolveSibling("durable-session.relocated.jsonl");
        Files.move(eventPath, relocated);
        Files.move(relocated, eventPath);
        manager.close();
    }

    @Test
    void pluginLifecycleEventsDoNotBecomePersistedSessionFacts() throws Exception {
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var scope = ServiceScope.global("event-boundary");
        var manager = new PluginManager(services, events, scope);
        manager.mountAll(List.of(new SessionPlugin(temp.toString())));
        var factory = services.findSingleton(scope, SessionFactory.class).orElseThrow();
        var recorder = factory.open("event-boundary-session", false);
        recorder.sessionStarted(new SessionHeader(1, temp.toString(), 1, "", null, false));
        recorder.userMessage("session fact");
        recorder.flush();
        var before = SessionEventRepository.read(temp.toString(), "event-boundary-session");
        var lifecycleEvents = new ArrayList<DynamicPluginManager.DynamicPluginLifecycleEvent>();
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class,
                lifecycleEvents::add);
        MewCodePlugin transientPlugin = new MewCodePlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of("transient-runtime-event", "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return CapabilityManifest.empty();
            }

            @Override public Registration mount(PluginContext context) {
                return Registration.noop();
            }
        };

        manager.dynamicPlugins().attach(transientPlugin, null);
        manager.dynamicPlugins().detach("transient-runtime-event", DetachMode.CASCADE);

        assertFalse(lifecycleEvents.isEmpty());
        assertEquals(before,
                SessionEventRepository.read(temp.toString(), "event-boundary-session"));
        manager.close();
    }
}
