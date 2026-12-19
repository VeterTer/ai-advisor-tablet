package dev.aiadvisor.tablet.structure;

import java.io.IOException;
import java.util.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

public final class GameBlueprints {
    private GameBlueprints() {}
    public static List<Blueprint> load(ResourceManager manager, String folder) {
        String prefix = folder + "/multiblocks";
        List<Blueprint> result = new ArrayList<>();
        var resources = manager.listResources(prefix, id -> id.getPath().endsWith(".nbt"));
        var ordered = new TreeMap<ResourceLocation, net.minecraft.server.packs.resources.Resource>(resources);
        int count = 0;
        for (var entry : ordered.entrySet()) {
            if (Thread.currentThread().isInterrupted() || ++count > 256) break;
            var location = entry.getKey();
            String path = location.getPath();
            if (!path.startsWith(prefix + "/")) continue;
            String id = location.getNamespace() + ":" + path.substring(prefix.length() + 1, path.length() - 4);
            try (var stream = entry.getValue().open()) {
                result.add(BlueprintNbt.read(id, stream));
            } catch (IOException | IllegalArgumentException ignored) {
                // An unsupported template must not invalidate the remaining data pack.
            }
        }
        return List.copyOf(result);
    }
}
