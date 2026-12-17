package com.jaworski.serialprotocol.service.enc;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Writes small S-57 base cells, so the suite needs no real chart (the real one must not be in this repository). */
public final class S57TestFile {

    static final int NODE = 110;
    static final int CONNECTED_NODE = 120;
    static final int EDGE = 130;

    private final ByteArrayOutputStream body = new ByteArrayOutputStream();
    private int features;
    private int vectors;
    int updateFlag = 1;
    int datum = 2;
    int soundingFactor = 10;

    record Ref(int type, int id, boolean reversed) {
    }

    static Ref ref(int type, int id) {
        return new Ref(type, id, false);
    }

    static Ref reversed(int id) {
        return new Ref(EDGE, id, true);
    }

    S57TestFile node(int type, int id, double lon, double lat) {
        return vector(type, id, Map.of("SG2D", positions(lon, lat)));
    }

    /** {lon, lat, depth} per sounding. */
    S57TestFile soundings(int id, double[]... points) {
        ByteBuffer b = buffer(12 * points.length);
        for (double[] p : points) {
            b.putInt(scaled(p[1])).putInt(scaled(p[0])).putInt((int) Math.round(p[2] * 10));
        }
        return vector(NODE, id, Map.of("SG3D", b.array()));
    }

    /** {lon, lat, lon, lat, ...} between the two connected nodes. */
    S57TestFile edge(int id, int begin, int end, double... between) {
        byte[] nodes = buffer(18)
                .put((byte) CONNECTED_NODE).putInt(begin).put((byte) 255).put((byte) 255).put((byte) 1).put((byte) 255)
                .put((byte) CONNECTED_NODE).putInt(end).put((byte) 255).put((byte) 255).put((byte) 2).put((byte) 255).array();
        return vector(EDGE, id, between.length == 0 ? Map.of("VRPT", nodes) : Map.of("VRPT", nodes, "SG2D", positions(between)));
    }

    S57TestFile feature(int objectClass, int primitive, Map<Integer, String> attributes, Ref... refs) {
        Map<String, byte[]> fields = new LinkedHashMap<>();
        fields.put("FRID", buffer(12).put((byte) 100).putInt(++features).put((byte) primitive).put((byte) 2)
                .putShort((short) objectClass).putShort((short) 1).put((byte) 1).array());
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        attributes.forEach((code, value) -> {
            text.writeBytes(buffer(2).putShort(code.shortValue()).array());
            text.writeBytes((value + "\u001f").getBytes(StandardCharsets.ISO_8859_1));
        });
        if (!attributes.isEmpty()) {
            fields.put("ATTF", text.toByteArray());
        }
        ByteBuffer pointers = buffer(8 * refs.length);
        for (Ref r : refs) {
            pointers.put((byte) r.type).putInt(r.id).put((byte) (r.reversed ? 2 : 1)).put((byte) 1).put((byte) 2);
        }
        fields.put("FSPT", pointers.array());
        body.writeBytes(record('D', fields));
        return this;
    }

    public byte[] build() {
        Map<String, byte[]> header = new LinkedHashMap<>();
        header.put("DSID", buffer(7).put((byte) 10).putInt(1).put((byte) updateFlag).put((byte) 6).array());
        header.put("DSSI", buffer(35).put(new byte[]{2, 0, 0}).putInt(0).putInt(0).putInt(features).putInt(0)
                .putInt(vectors).putInt(0).putInt(0).putInt(0).array());
        Map<String, byte[]> parameters = Map.of("DSPM", buffer(24).put((byte) 20).putInt(1).put((byte) datum).put((byte) 3)
                .put((byte) 3).putInt(2000).put(new byte[]{1, 1, 1, 1}).putInt(10_000_000).putInt(soundingFactor).array());
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.writeBytes(record('L', Map.of("0000", new byte[]{})));
        file.writeBytes(record('D', header));
        file.writeBytes(record('D', parameters));
        file.writeBytes(body.toByteArray());
        return file.toByteArray();
    }

    /**
     * A chart of the size of the lake: a depth area with an island, a buoy, an obstruction, two soundings, a pontoon
     * line without a scale limit and a road, which is not drawn.
     */
    public static S57TestFile lake() {
        return new S57TestFile()
                .node(CONNECTED_NODE, 1, 19.509, 53.612)
                .node(CONNECTED_NODE, 2, 19.523, 53.6005)
                .node(CONNECTED_NODE, 3, 19.512, 53.606)
                .edge(1, 1, 2, 19.523, 53.612)
                .edge(2, 1, 2, 19.509, 53.6005)
                .edge(3, 3, 3, 19.513, 53.606, 19.513, 53.607)
                .node(NODE, 1, 19.511, 53.607)
                .node(NODE, 2, 19.514, 53.605)
                .soundings(3, new double[]{19.515, 53.604, 3.4}, new double[]{19.516, 53.604, 0.6})
                .feature(42, S57Reader.AREA, Map.of(87, "2", 88, "3"), ref(EDGE, 1), reversed(2), ref(EDGE, 3))
                .feature(17, S57Reader.POINT, Map.of(116, "Pr\u00f3ba", 133, "1999", 75, "3,1"),
                        ref(NODE, 1))
                .feature(86, S57Reader.POINT, Map.of(133, "499", 179, "1.4"), ref(NODE, 2))
                .feature(129, S57Reader.POINT, Map.of(133, "1499"), ref(NODE, 3))
                .feature(95, S57Reader.LINE, Map.of(116, "Pier"), ref(EDGE, 1))
                .feature(116, S57Reader.LINE, Map.of(133, "1499"), ref(EDGE, 2));
    }

    private S57TestFile vector(int type, int id, Map<String, byte[]> geometry) {
        vectors++;
        Map<String, byte[]> fields = new LinkedHashMap<>();
        fields.put("VRID", buffer(8).put((byte) type).putInt(id).putShort((short) 1).put((byte) 1).array());
        fields.putAll(geometry);
        body.writeBytes(record('D', fields));
        return this;
    }

    private static byte[] positions(double... lonLat) {
        ByteBuffer b = buffer(4 * lonLat.length);
        for (int i = 0; i < lonLat.length; i += 2) {
            b.putInt(scaled(lonLat[i + 1])).putInt(scaled(lonLat[i]));
        }
        return b.array();
    }

    private static int scaled(double degrees) {
        return (int) Math.round(degrees * 10_000_000);
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** ISO 8211 record: leader, directory (4 digits of length, 4 of position, 4 of tag), fields. */
    private static byte[] record(char type, Map<String, byte[]> fields) {
        StringBuilder directory = new StringBuilder();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        fields.forEach((tag, value) -> {
            directory.append(tag).append("%04d%04d".formatted(value.length + 1, data.size()));
            data.writeBytes(value);
            data.write(0x1e);
        });
        directory.append('\u001e');
        int start = 24 + directory.length();
        String leader = "%05d %c     %05d   4404".formatted(start + data.size(), type, start);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes((leader + directory).getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(data.toByteArray());
        return out.toByteArray();
    }
}
