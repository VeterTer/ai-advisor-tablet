package dev.aiadvisor.tablet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StarterTabletTest {
    @TempDir Path root;

    @Test void starterBindingPersistsPerPlayerAndWorldAndDoesNotReissue() {
        UUID owner = UUID.randomUUID(), newcomer = UUID.randomUUID();
        UUID starter;
        Path firstWorld = root.resolve("first");
        try (var runtime = new AdvisorRuntime(firstWorld)) {
            starter = runtime.activateStarter(owner).orElseThrow();
            assertTrue(runtime.isActive(owner, starter));
            assertTrue(runtime.activateStarter(owner).isEmpty());
        }
        try (var runtime = new AdvisorRuntime(firstWorld)) {
            assertTrue(runtime.activateStarter(owner).isEmpty());
            assertTrue(runtime.isActive(owner, starter));
            assertTrue(runtime.activateStarter(newcomer).isPresent());
        }
        try (var runtime = new AdvisorRuntime(root.resolve("second"))) {
            assertNotEquals(starter, runtime.activateStarter(owner).orElseThrow());
        }
    }

    @Test void neverRevokesExistingTabletAndExistingReplacementStillWorks() {
        UUID owner = UUID.randomUUID();
        try (var runtime = new AdvisorRuntime(root)) {
            UUID crafted = runtime.activate(owner);
            assertTrue(runtime.activateStarter(owner).isEmpty());
            assertTrue(runtime.isActive(owner, crafted));

            UUID replacement = runtime.activate(owner);
            assertTrue(runtime.activateStarter(owner).isEmpty());
            assertTrue(runtime.isActive(owner, replacement));
            assertFalse(runtime.isActive(owner, crafted));
        }
    }

    @Test void storageFailureDoesNotConsumeTheStarterGrant() throws Exception {
        UUID owner = UUID.randomUUID();
        try (var runtime = new AdvisorRuntime(root)) {
            Path data = root.resolve("data/ai-advisor-tablet");
            Files.createDirectories(data);
            Path blockingDir = Files.createDirectory(data.resolve("active.json"));
            Files.writeString(blockingDir.resolve("blocker"), "Intentional test fixture");
            assertThrows(IllegalStateException.class, () -> runtime.activateStarter(owner));
            Files.delete(blockingDir.resolve("blocker"));
            Files.delete(blockingDir);
            assertTrue(runtime.activateStarter(owner).isPresent());
        }
    }
}
