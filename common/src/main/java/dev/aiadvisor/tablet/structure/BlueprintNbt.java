package dev.aiadvisor.tablet.structure;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Reads position, size and palette only; entity and block-entity payloads are never sent to clients. */
public final class BlueprintNbt {
    private static final Set<String> AIR = Set.of("minecraft:air", "minecraft:cave_air",
        "minecraft:void_air", "minecraft:structure_void");
    private BlueprintNbt() {}

    public static Blueprint read(String id, InputStream source) throws IOException {
        try (var in = new DataInputStream(new Bounded(new GZIPInputStream(source)))) {
            if (in.readUnsignedByte() != 10) throw new IOException("Not a structure compound");
            in.readUTF();
            Map<String,Object> root = compound(in, 0);
            List<?> size = list(root.get("size")), blocks = list(root.get("blocks"));
            Object rawPalette = root.get("palette");
            if (rawPalette == null) {
                List<?> variants = list(root.get("palettes"));
                if (variants.size() != 1) throw new IOException("Multiple weighted palettes are not supported");
                rawPalette = variants.get(0);
            }
            List<?> states = list(rawPalette);
            if (states.size() > Blueprint.MAX_PALETTE || size.size() != 3) throw new IOException("Structure size");
            List<String> palette = new ArrayList<>();
            int[] remap = new int[states.size()];
            Arrays.fill(remap, -1);
            for (int n = 0; n < states.size(); n++) {
                var entry = map(states.get(n));
                if (!(entry.get("Name") instanceof String name)) throw new IOException("Missing palette name");
                if (AIR.contains(name)) continue;
                var props = new TreeMap<String,String>();
                if (entry.get("Properties") != null) {
                    for (var e : map(entry.get("Properties")).entrySet()) {
                        if (!(e.getValue() instanceof String property)) throw new IOException("Invalid property");
                        props.put(e.getKey(), property);
                    }
                }
                StringJoiner joined = new StringJoiner(",", "[", "]");
                props.forEach((k,v) -> joined.add(k+"="+v));
                remap[n] = palette.size();
                palette.add(props.isEmpty() ? name : name + joined);
            }
            List<Blueprint.Cell> cells = new ArrayList<>();
            for (Object raw : blocks) {
                Map<String,Object> entry = map(raw);
                int state = integer(entry.get("state"));
                if (state < 0 || state >= remap.length) throw new IOException("Unknown palette index");
                if (remap[state] < 0) continue;
                List<?> pos = list(entry.get("pos"));
                if (pos.size() != 3 || cells.size() >= Blueprint.MAX_BLOCKS) throw new IOException("Structure positions");
                cells.add(new Blueprint.Cell(integer(pos.get(0)), integer(pos.get(1)), integer(pos.get(2)), remap[state]));
            }
            return new Blueprint(id, integer(size.get(0)), integer(size.get(1)), integer(size.get(2)), palette, cells);
        }
    }

    private static List<?> list(Object value) throws IOException {
        if (value instanceof List<?> list) return list;
        throw new IOException("Expected list");
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> map(Object value) throws IOException {
        if (value instanceof Map<?,?> map) return (Map<String,Object>)map;
        throw new IOException("Expected compound");
    }

    private static int integer(Object value) throws IOException {
        if (value instanceof Integer i) return i;
        throw new IOException("Expected integer");
    }

    private static Map<String,Object> compound(DataInputStream in, int depth) throws IOException {
        if (depth > 24) throw new IOException("NBT depth");
        Map<String,Object> values = new HashMap<>();
        for (int tag = in.readUnsignedByte(); tag != 0; tag = in.readUnsignedByte()) {
            String key = in.readUTF();
            Object value = readTag(in, tag, depth + 1);
            if (values.putIfAbsent(key, value) != null) throw new IOException("Duplicate NBT tag");
        }
        return values;
    }

    private static Object readTag(DataInputStream in, int tag, int depth) throws IOException {
        if (depth > 24) throw new IOException("NBT depth");
        return switch (tag) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7, 11, 12 -> {
                int length = in.readInt();
                if (length < 0 || length > 262144) throw new IOException("NBT array length");
                in.skipNBytes((long)length * (tag == 7 ? 1 : tag == 11 ? 4 : 8));
                yield Boolean.TRUE;
            }
            case 8 -> in.readUTF();
            case 9 -> {
                int type = in.readUnsignedByte(), length = in.readInt();
                if (length < 0 || length > 32768 || (length > 0 && (type < 1 || type > 12))) throw new IOException("NBT list length or type");
                List<Object> values = new ArrayList<>(length);
                for (int n = 0; n < length; n++) values.add(readTag(in, type, depth + 1));
                yield values;
            }
            case 10 -> compound(in, depth + 1);
            default -> throw new IOException("Unsupported NBT tag");
        };
    }

    private static final class Bounded extends FilterInputStream {
        private int left = 1024 * 1024;
        Bounded(InputStream input) { super(input); }
        private void check() throws IOException { if (left == 0) throw new IOException("Decompressed NBT too large"); }
        @Override public int read() throws IOException {
            check(); int next = in.read(); if (next >= 0) left--; return next;
        }
        @Override public int read(byte[] bytes, int offset, int len) throws IOException {
            if (len == 0) return 0;
            check(); int n = in.read(bytes, offset, Math.min(left, len)); if (n > 0) left -= n; return n;
        }
        @Override public long skip(long bytes) throws IOException {
            if (bytes <= 0) return 0;
            check(); long n = in.skip(Math.min(bytes, left)); left -= (int)n; return n;
        }
    }
}
