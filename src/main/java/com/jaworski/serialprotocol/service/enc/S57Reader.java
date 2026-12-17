package com.jaworski.serialprotocol.service.enc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads the features of an S-57 ed. 3.1 base cell (ISO 8211, chain-node topology, WGS84).
 * Every offset in the file is checked and the output is bounded, so a damaged file ends in an {@link S57Exception}.
 * shortcut: masked edges (MASK = 1) are kept and update files (.001) are refused, until a chart needs them.
 */
final class S57Reader {

    static final int POINT = 1;
    static final int LINE = 2;
    static final int AREA = 3;

    /** Features may share edges, so the file size alone does not bound the output. */
    static final int MAX_POSITIONS = 1_000_000;

    private static final int LEADER = 24;
    private static final int FIELD_END = 0x1e;
    private static final int UNIT_END = 0x1f;
    private static final int WGS84 = 2;
    private static final int UPDATE_FILE = 2;

    /**
     * @param parts points: one {lon, lat} or, for soundings, {lon, lat, depth} per point; lines and areas: one flat
     *              {lon, lat, lon, lat, ...} per line or ring
     */
    record Feature(int objectClass, int primitive, Map<Integer, String> attributes, List<double[]> parts) {
    }

    private record Vector(double[] positions, double[] soundings, long begin, long end) {
    }

    private record RawFeature(int objectClass, int primitive, Map<Integer, String> attributes, ByteBuffer pointers) {
    }

    private final Map<Long, Vector> vectors = new HashMap<>();
    private final List<RawFeature> features = new ArrayList<>();
    private double coordinateFactor;
    private double soundingFactor;
    private long statedFeatures;
    private long statedVectors;
    private int positions;

    private S57Reader() {
    }

    static List<Feature> read(byte[] file) throws S57Exception {
        // the leader of the first record: 5 digits of length, then 'L' at offset 6
        if (file.length < LEADER || file[6] != 'L') {
            throw new S57Exception("it is not an S-57 chart (ISO 8211 file)");
        }
        try {
            return new S57Reader().readAll(file);
        } catch (RuntimeException e) {
            // an offset, a number or a reference that does not fit the file
            throw new S57Exception("it is damaged or incomplete (" + e.getMessage() + ")", e);
        }
    }

    private List<Feature> readAll(byte[] file) throws S57Exception {
        int at = 0;
        while (at < file.length) {
            int length = number(file, at, 5);
            Objects.checkFromIndexSize(at, length, file.length);
            // the first record only describes the fields
            if (at > 0) {
                readRecord(file, at, length);
            }
            at += Math.max(length, LEADER);
        }
        if (coordinateFactor <= 0) {
            throw new S57Exception("it has no coordinate parameters (DSPM)");
        }
        if (features.size() < statedFeatures || vectors.size() < statedVectors) {
            throw new S57Exception("it is incomplete: " + features.size() + " of " + statedFeatures + " objects, "
                    + vectors.size() + " of " + statedVectors + " geometry records");
        }
        List<Feature> result = new ArrayList<>(features.size());
        for (RawFeature f : features) {
            result.add(new Feature(f.objectClass, f.primitive, f.attributes, parts(f)));
        }
        return result;
    }

    private void readRecord(byte[] file, int start, int length) throws S57Exception {
        int dataStart = number(file, start + 12, 5);
        int lengthDigits = number(file, start + 20, 1);
        int offsetDigits = number(file, start + 21, 1);
        int tagSize = number(file, start + 23, 1);

        Map<String, List<ByteBuffer>> fields = new HashMap<>();
        for (int d = start + LEADER; file[d] != FIELD_END; d += tagSize + lengthDigits + offsetDigits) {
            int size = number(file, d + tagSize, lengthDigits);
            int offset = number(file, d + tagSize + lengthDigits, offsetDigits);
            Objects.checkFromIndexSize(dataStart + offset, size, length);
            // the last byte of a field is its terminator
            ByteBuffer value = ByteBuffer.wrap(file, start + dataStart + offset, size - 1).slice().order(ByteOrder.LITTLE_ENDIAN);
            fields.computeIfAbsent(new String(file, d, tagSize, StandardCharsets.US_ASCII), t -> new ArrayList<>()).add(value);
        }
        if (fields.containsKey("VRID")) {
            readVector(fields);
        } else if (fields.containsKey("FRID")) {
            readFeature(fields);
        } else {
            readHeader(fields);
        }
    }

    private void readHeader(Map<String, List<ByteBuffer>> fields) throws S57Exception {
        for (ByteBuffer id : all(fields, "DSID")) {
            if (id.get(5) == UPDATE_FILE) {
                throw new S57Exception("it is an update file, the base chart (.000) is needed");
            }
        }
        for (ByteBuffer counts : all(fields, "DSSI")) {
            // meta, cartographic, geo and collection features; isolated and connected nodes, edges, faces
            statedFeatures = unsigned(counts, 3) + unsigned(counts, 7) + unsigned(counts, 11) + unsigned(counts, 15);
            statedVectors = unsigned(counts, 19) + unsigned(counts, 23) + unsigned(counts, 27) + unsigned(counts, 31);
        }
        for (ByteBuffer parameters : all(fields, "DSPM")) {
            if (parameters.get(5) != WGS84 || parameters.get(15) != 1) {
                throw new S57Exception("its coordinates are not WGS84 latitude and longitude");
            }
            coordinateFactor = unsigned(parameters, 16);
            soundingFactor = unsigned(parameters, 20);
        }
    }

    private void readVector(Map<String, List<ByteBuffer>> fields) {
        long begin = -1;
        long end = -1;
        for (ByteBuffer nodes : all(fields, "VRPT")) {
            for (int p = 0; p < nodes.limit(); p += 9) {
                int topology = nodes.get(p + 7);
                if (topology == 1) {
                    begin = key(nodes, p);
                } else if (topology == 2) {
                    end = key(nodes, p);
                }
            }
        }
        vectors.put(key(fields.get("VRID").getFirst(), 0),
                new Vector(coordinates(all(fields, "SG2D"), 2), coordinates(all(fields, "SG3D"), 3), begin, end));
    }

    /** Latitude comes first in the file, longitude first in the result. */
    private double[] coordinates(List<ByteBuffer> values, int size) {
        List<double[]> pieces = new ArrayList<>();
        for (ByteBuffer v : values) {
            double[] out = new double[v.limit() / (4 * size) * size];
            for (int i = 0; i < out.length; i += size) {
                out[i] = v.getInt(4 * i + 4) / coordinateFactor;
                out[i + 1] = v.getInt(4 * i) / coordinateFactor;
                if (size == 3) {
                    out[i + 2] = v.getInt(4 * i + 8) / soundingFactor;
                }
            }
            pieces.add(out);
        }
        return join(pieces, 0);
    }

    private void readFeature(Map<String, List<ByteBuffer>> fields) {
        ByteBuffer id = fields.get("FRID").getFirst();
        Map<Integer, String> attributes = new HashMap<>();
        all(fields, "ATTF").forEach(v -> readAttributes(v, attributes));
        List<ByteBuffer> pointers = all(fields, "FSPT");
        features.add(new RawFeature(Short.toUnsignedInt(id.getShort(7)), Byte.toUnsignedInt(id.get(5)), attributes,
                pointers.isEmpty() ? ByteBuffer.allocate(0) : pointers.getFirst()));
    }

    private static void readAttributes(ByteBuffer v, Map<Integer, String> attributes) {
        while (v.remaining() > 2) {
            int code = Short.toUnsignedInt(v.getShort());
            int start = v.position();
            int end = start;
            while (v.get(end) != UNIT_END) {
                end++;
            }
            byte[] value = new byte[end - start];
            v.get(start, value);
            attributes.put(code, new String(value, StandardCharsets.ISO_8859_1));
            v.position(end + 1);
        }
    }

    private List<double[]> parts(RawFeature f) throws S57Exception {
        List<double[]> parts = new ArrayList<>();
        if (f.primitive == POINT) {
            for (int p = 0; p < f.pointers.limit(); p += 8) {
                Vector node = vector(key(f.pointers, p));
                split(node.soundings, 3, parts);
                split(node.positions, 2, parts);
            }
            return parts;
        }
        // edges of the line or ring that is being put together
        List<double[]> open = new ArrayList<>();
        for (int p = 0; p < f.pointers.limit(); p += 8) {
            double[] edge = edge(vector(key(f.pointers, p)), f.pointers.get(p + 5) == 2);
            if (!open.isEmpty() && !meet(open.getLast(), edge)) {
                parts.add(join(open, 2));
                open.clear();
            }
            open.add(edge);
            if (f.primitive == AREA && meet(edge, open.getFirst())) {
                parts.add(join(open, 2));
                open.clear();
            }
        }
        if (!open.isEmpty()) {
            parts.add(join(open, 2));
        }
        return parts;
    }

    /** The edge with its nodes, in drawing direction. */
    private double[] edge(Vector vector, boolean reversed) throws S57Exception {
        List<double[]> pieces = new ArrayList<>();
        if (vector.begin >= 0) {
            pieces.add(vector(vector.begin).positions);
        }
        pieces.add(vector.positions);
        if (vector.end >= 0) {
            pieces.add(vector(vector.end).positions);
        }
        double[] line = join(pieces, 0);
        count(line.length / 2);
        if (reversed) {
            double[] back = new double[line.length];
            for (int i = 0; i < line.length; i += 2) {
                back[i] = line[line.length - 2 - i];
                back[i + 1] = line[line.length - 1 - i];
            }
            return back;
        }
        return line;
    }

    private void split(double[] values, int size, List<double[]> into) throws S57Exception {
        count(values.length / size);
        for (int i = 0; i < values.length; i += size) {
            into.add(Arrays.copyOfRange(values, i, i + size));
        }
    }

    private void count(int added) throws S57Exception {
        positions += added;
        if (positions > MAX_POSITIONS) {
            throw new S57Exception("it has more than " + MAX_POSITIONS + " positions");
        }
    }

    private Vector vector(long key) {
        Vector vector = vectors.get(key);
        if (vector == null) {
            throw new IllegalArgumentException("a geometry record is missing");
        }
        return vector;
    }

    /** True when {@code line} ends where {@code next} starts. */
    private static boolean meet(double[] line, double[] next) {
        return line[line.length - 2] == next[0] && line[line.length - 1] == next[1];
    }

    /** One array of all pieces; {@code skip} leading values of every piece but the first are left out. */
    private static double[] join(List<double[]> pieces, int skip) {
        if (pieces.size() == 1) {
            return pieces.getFirst();
        }
        int size = pieces.stream().mapToInt(p -> p.length).sum() - skip * Math.max(0, pieces.size() - 1);
        double[] out = new double[size];
        int at = 0;
        for (int i = 0; i < pieces.size(); i++) {
            int from = i == 0 ? 0 : skip;
            int length = pieces.get(i).length - from;
            System.arraycopy(pieces.get(i), from, out, at, length);
            at += length;
        }
        return out;
    }

    private static List<ByteBuffer> all(Map<String, List<ByteBuffer>> fields, String tag) {
        return fields.getOrDefault(tag, List.of());
    }

    /** Record name (type and number) as one key. */
    private static long key(ByteBuffer v, int at) {
        return (long) Byte.toUnsignedInt(v.get(at)) << 32 | unsigned(v, at + 1);
    }

    private static long unsigned(ByteBuffer v, int at) {
        return Integer.toUnsignedLong(v.getInt(at));
    }

    private static int number(byte[] file, int at, int digits) {
        return Integer.parseUnsignedInt(new String(file, at, digits, StandardCharsets.US_ASCII));
    }
}
