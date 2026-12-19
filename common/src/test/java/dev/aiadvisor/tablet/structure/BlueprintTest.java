package dev.aiadvisor.tablet.structure;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BlueprintTest {
    @Test void demoFilesRepresentSameBlueprintAndKeepHoles() throws IOException {
        var legacy = readDemo("mc1201", "structures");
        var modern = readDemo("mc1211", "structure");
        assertEquals(legacy, modern);
        assertEquals(3, modern.width());
        assertEquals(3, modern.height());
        assertEquals(3, modern.depth());
        assertEquals(Map.of("minecraft:glowstone",1,"minecraft:polished_andesite",5,"minecraft:stone_bricks",9), modern.materials());
        assertFalse(modern.cells().stream().anyMatch(c->c.x()==1 && c.y()==1 && c.z()==0));
        assertEquals(modern, Blueprint.decode(modern.encode()));
    }

    private Blueprint readDemo(String version, String directory) throws IOException {
        Path file = Path.of("src",version,"resources","data","ai_advisor_tablet",directory,"multiblocks","demo_arch.nbt");
        try (var input = Files.newInputStream(file)) { return BlueprintNbt.read("ai_advisor_tablet:demo_arch", input); }
    }

    @Test void rotatesNonSquareFootprintAroundAnchor() {
        var cell = new Blueprint.Cell(0,1,0,3);
        assertEquals(new Blueprint.Cell(3,1,0,3),cell.rotate(1,2,4));
        assertEquals(new Blueprint.Cell(1,1,3,3),cell.rotate(2,2,4));
        assertEquals(new Blueprint.Cell(0,1,1,3),cell.rotate(3,2,4));
        assertEquals(cell,cell.rotate(4,2,4));
    }

    @Test void invalidAndDuplicateCoordinatesAreRejected() {
        var palette=List.of("minecraft:oak_log[axis=x]");
        var cell = new Blueprint.Cell(1,0,0,0);
        assertThrows(IllegalArgumentException.class,()->new Blueprint("mod:test",1,2,1,palette,List.of(cell)));
        assertThrows(IllegalArgumentException.class,()->new Blueprint("mod:test",2,2,1,palette,List.of(cell,cell)));
        var valid = new Blueprint("mod:test",2,2,1,palette,List.of(cell));
        var packed = valid.encode();
        packed.addProperty("cells","A".repeat(25000));
        assertThrows(IllegalArgumentException.class,()->Blueprint.decode(packed));
        assertEquals(Map.of("minecraft:oak_log",1),valid.materials());
    }

    @Test void brokenTemplateFailsCleanly() {
        assertThrows(IOException.class,()->BlueprintNbt.read("mod:test",new ByteArrayInputStream(new byte[0])));
    }
}
