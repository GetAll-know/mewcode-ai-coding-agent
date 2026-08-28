package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceRegistryTest {

    @Test
    void mutationMethodsAreNotPublicPluginApi() throws Exception {
        assertFalse(java.lang.reflect.Modifier.isPublic(ServiceRegistry.class
                .getDeclaredMethod("registerSingleton", ServiceScope.class,
                        Class.class, Object.class).getModifiers()));
        assertFalse(java.lang.reflect.Modifier.isPublic(ServiceRegistry.class
                .getDeclaredMethod("registerProvider", ServiceScope.class,
                        Class.class, String.class, Object.class).getModifiers()));
    }

    interface Greeting { String value(); }
    record GreetingImpl(String value) implements Greeting { }

    @Test
    void scopedSingletonAndProvidersOverrideParentsWithoutCreatingReadLayers() throws Exception {
        ServiceRegistry registry = new ServiceRegistry();
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("coding", ScopeType.PROFILE);
        ServiceScope agent = profile.child("agent-1", ScopeType.AGENT);
        assertThrows(IllegalArgumentException.class,
                () -> profile.child("invalid-global", ScopeType.GLOBAL));
        assertThrows(IllegalArgumentException.class,
                () -> profile.child("invalid-profile", ScopeType.PROFILE));

        assertTrue(registry.findSingleton(profile, Greeting.class).isEmpty());
        assertEquals(0, registry.layerCount());

        Greeting globalGreeting = new GreetingImpl("global");
        Registration singleton = registry.registerSingleton(global, Greeting.class, globalGreeting);
        Registration globalProvider = registry.registerProvider(
                global, Greeting.class, "default", globalGreeting);
        Greeting profileGreeting = new GreetingImpl("profile");
        Registration profileProvider = registry.registerProvider(
                profile, Greeting.class, "default", profileGreeting);

        assertSame(globalGreeting, registry.findSingleton(profile, Greeting.class).orElseThrow());
        assertSame(profileGreeting, registry.findProvider(
                profile, Greeting.class, "default").orElseThrow());
        assertSame(profileGreeting, registry.findProvider(
                agent, Greeting.class, "default").orElseThrow());
        assertTrue(registry.findProvider(global, Greeting.class, "default")
                .filter(value -> value == profileGreeting).isEmpty());
        assertEquals("profile", registry.providers(profile, Greeting.class).get("default").value());
        assertEquals(2, registry.layerCount());

        profileProvider.close();
        assertFalse(registry.hasLayer(profile));
        assertSame(globalGreeting, registry.findProvider(
                profile, Greeting.class, "default").orElseThrow());
        globalProvider.close();
        singleton.close();
        assertEquals(0, registry.layerCount());
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void duplicateAndTypeMismatchFailExplicitly() throws Exception {
        ServiceRegistry registry = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        Registration first = registry.registerSingleton(
                scope, Greeting.class, new GreetingImpl("one"));

        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
                () -> registry.registerSingleton(scope, Greeting.class, new GreetingImpl("two")));
        assertTrue(duplicate.getMessage().contains("already registered"));
        assertThrows(IllegalArgumentException.class,
                () -> registry.registerSingleton(scope, (Class) Greeting.class, "wrong type"));

        Registration provider = registry.registerProvider(
                scope, Greeting.class, "named", new GreetingImpl("one"));
        assertThrows(IllegalStateException.class,
                () -> registry.registerProvider(
                        scope, Greeting.class, "named", new GreetingImpl("two")));
        provider.close();
        first.close();
    }
}
