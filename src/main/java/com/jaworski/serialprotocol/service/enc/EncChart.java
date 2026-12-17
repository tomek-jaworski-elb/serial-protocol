package com.jaworski.serialprotocol.service.enc;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.jaworski.serialprotocol.configuration.ChartMapProperties;
import com.jaworski.serialprotocol.configuration.EncChartProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The ENC chart of {@code chart.enc.file}, read once at start-up and kept as the JSON the pages draw. A file that cannot
 * be used is reported by {@link #failure()} and in the log, and the map image stays: it never stops the start-up.
 */
@Slf4j
@Component
public class EncChart {

    static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    // S-57 attribute codes
    private static final int COLOUR = 75;
    private static final int DRVAL1 = 87;
    private static final int OBJNAM = 116;
    private static final int SCAMIN = 133;
    private static final int VALDCO = 174;
    private static final int VALSOU = 179;

    /** The scale limit of the buoys, given to underwater obstructions too. */
    private static final double MARKS_SCALE = 1999;

    /** Map units per metre and the offsets of getScaledPoints() in common/ship-geometry.js. */
    private static final double UNITS_PER_METRE = 2.407;
    private static final double EAST_OFFSET = 64;
    private static final double NORTH_OFFSET = 506;

    // WGS84 to lake metres. They belong to the lake's coordinate system, not to a chart edition: docs/enc-map-plan.md, Position.
    private static final double LON_ORIGIN = 19.511;
    private static final double LAT_ORIGIN = 53.607;
    private static final double EAST_PER_LON = 64853.775;
    private static final double EAST_PER_LAT = 22880.728;
    private static final double EAST_ORIGIN = 174.188;
    private static final double NORTH_PER_LON = -13607.825;
    private static final double NORTH_PER_LAT = 109047.664;
    private static final double NORTH_ORIGIN = -202.775;

    /**
     * One object of the chart.
     *
     * @param type    P, L or A
     * @param parts   lake metres, the system of the ships' positions: {east, north} or {east, north, depth} per point,
     *                flat {east, north, east, north, ...} per line or ring (even-odd fill)
     * @param max     the object is drawn while the map scale denominator is at most this; null = always
     * @param nameMax the same for its name
     * @param colour  S-57 colour codes, "3" or "3,1,3"
     * @param depth   of a depth area (its shallow end), a contour or an obstruction
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Item(char type, List<double[]> parts, Integer max, String name, Integer nameMax, String colour, Double depth) {
    }

    /** @param group threshold group, null for none; the marks are always printed */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Layer(String group, List<Item> objects) {
    }

    private final byte[] json;
    private final String eTag;
    private final String failure;

    @Autowired
    public EncChart(EncChartProperties properties) {
        this(properties.file(), Path.of("config", "enc-chart.yml"));
    }

    /** @param settings optional file that overrides the shipped thresholds */
    public EncChart(String file, Path settings) {
        byte[] chart = null;
        String reason = null;
        if (file != null && !file.isBlank()) {
            try {
                chart = load(Path.of(file.trim()).toAbsolutePath().normalize(), settings);
            } catch (S57Exception e) {
                reason = e.getMessage();
            } catch (InvalidPathException e) {
                reason = "it is not a valid path (" + e.getReason() + ")";
            } catch (IOException | RuntimeException e) {
                reason = "it cannot be read (" + e + ")";
            }
        }
        if (reason != null) {
            log.error("ENC chart {} is not used, the map image stays: {}; fix the file or set chart.enc.file (CHART_ENC_FILE) to blank, then restart",
                    file, reason);
        }
        json = chart;
        failure = reason;
        // weak, because Tomcat may skip compressing a response with a strong one
        eTag = chart == null ? null : "W/\"" + DigestUtils.md5DigestAsHex(chart) + "\"";
    }

    /** The chart for the pages; empty when none is configured or it cannot be used. */
    public Optional<byte[]> json() {
        return Optional.ofNullable(json);
    }

    public String eTag() {
        return eTag;
    }

    /** Why the configured file is not used; empty when it is, or when none is configured. */
    public Optional<String> failure() {
        return Optional.ofNullable(failure);
    }

    private static byte[] load(Path file, Path settingsFile) throws IOException, S57Exception {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new S57Exception("it is not a readable regular file");
        }
        byte[] content;
        try (InputStream in = Files.newInputStream(file)) {
            content = in.readNBytes(MAX_FILE_BYTES + 1);
        }
        if (content.length > MAX_FILE_BYTES) {
            throw new S57Exception("it is larger than " + MAX_FILE_BYTES / 1024 / 1024 + " MB");
        }
        List<S57Reader.Feature> features = S57Reader.read(content);
        EncChartSettings settings = EncChartSettings.load(settingsFile);

        Map<EncClass, Layer> layers = new EnumMap<>(EncClass.class);
        Map<Integer, Integer> notDrawn = new TreeMap<>();
        Map<String, Integer> wrongGeometry = new TreeMap<>();
        for (S57Reader.Feature f : features) {
            EncClass type = EncClass.of(f.objectClass());
            if (type == null || f.parts().isEmpty()) {
                notDrawn.merge(f.objectClass(), 1, Integer::sum);
                continue;
            }
            String group = type.group() == null ? null : type.group().key();
            Item item = item(type, f, settings);
            layers.computeIfAbsent(type, t -> new Layer(group, new ArrayList<>())).objects().add(item);
            if (!type.draws(f.primitive())) {
                wrongGeometry.merge(type + "/" + item.type(), 1, Integer::sum);
            }
        }
        requireLake(layers);
        byte[] json = JsonMapper.shared().writeValueAsBytes(layers);
        log.info("ENC chart {}: {} objects, {} kB for the pages; object classes that are not drawn (code=count): {}",
                file, features.size(), json.length / 1024, notDrawn);
        if (!wrongGeometry.isEmpty()) {
            log.warn("ENC chart {}: the pages have no drawing for these objects (class/geometry P, L or A=count): {}", file, wrongGeometry);
        }
        return json;
    }

    private static Item item(EncClass type, S57Reader.Feature f, EncChartSettings settings) throws S57Exception {
        Map<Integer, String> attributes = f.attributes();
        Double scale = number(attributes, SCAMIN);
        if (type == EncClass.OBSTRN && scale != null) {
            scale = Math.max(scale, MARKS_SCALE);
        }
        Double depth = switch (type) {
            case DEPARE -> number(attributes, DRVAL1);
            case DEPCNT -> number(attributes, VALDCO);
            case OBSTRN -> number(attributes, VALSOU);
            default -> null;
        };
        char shape = switch (f.primitive()) {
            case S57Reader.POINT -> 'P';
            case S57Reader.LINE -> 'L';
            case S57Reader.AREA -> 'A';
            default -> throw new S57Exception("an object has an unknown geometry type " + f.primitive());
        };
        if (type == EncClass.SOUNDG && f.parts().stream().anyMatch(p -> p.length != 3 || !Double.isFinite(p[2]))) {
            throw new S57Exception("a sounding has no depth");
        }
        String name = attributes.get(OBJNAM);
        boolean named = name != null && !name.isBlank();
        return new Item(shape, f.parts().stream().map(p -> toLake(p, shape == 'P' ? p.length : 2)).toList(),
                limit(scale, settings.coefficient(type.group())),
                named ? name : null, named ? limit(scale, settings.coefficient(EncGroup.NAMES)) : null,
                attributes.get(COLOUR), depth);
    }

    private static Integer limit(Double scale, double coefficient) {
        return scale == null ? null : (int) Math.round(scale / coefficient);
    }

    private static Double number(Map<Integer, String> attributes, int code) throws S57Exception {
        String text = attributes.get(code);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            double value = Double.parseDouble(text.trim());
            if (!Double.isFinite(value)) {
                throw new NumberFormatException("not finite"); // "NaN" parses, but the pages cannot draw it
            }
            return value;
        } catch (NumberFormatException e) {
            throw new S57Exception("attribute " + code + " is not a number: '" + text + "'", e);
        }
    }

    /**
     * WGS84 to the lake metres the ships report (east = positionY, north = positionX), rounded to centimetres.
     *
     * @param stride values per position; those after longitude and latitude are copied
     */
    static double[] toLake(double[] positions, int stride) {
        double[] out = positions.clone();
        for (int i = 0; i < out.length; i += stride) {
            double lon = positions[i] - LON_ORIGIN;
            double lat = positions[i + 1] - LAT_ORIGIN;
            out[i] = Math.round((EAST_PER_LON * lon + EAST_PER_LAT * lat + EAST_ORIGIN) * 100) / 100.0;
            out[i + 1] = Math.round((NORTH_PER_LON * lon + NORTH_PER_LAT * lat + NORTH_ORIGIN) * 100) / 100.0;
        }
        return out;
    }

    /** The inverse of {@link #toLake}: lake metres to {longitude, latitude}. */
    public static double[] toWgs84(double east, double north) {
        double e = east - EAST_ORIGIN;
        double n = north - NORTH_ORIGIN;
        double determinant = EAST_PER_LON * NORTH_PER_LAT - EAST_PER_LAT * NORTH_PER_LON;
        return new double[]{LON_ORIGIN + (NORTH_PER_LAT * e - EAST_PER_LAT * n) / determinant,
                LAT_ORIGIN + (EAST_PER_LON * n - NORTH_PER_LON * e) / determinant};
    }

    /** A chart of another place would leave the ships on an empty page: it has to cover the middle half of the map image. */
    private static void requireLake(Map<EncClass, Layer> layers) throws S57Exception {
        double west = Double.POSITIVE_INFINITY;
        double south = Double.POSITIVE_INFINITY;
        double east = Double.NEGATIVE_INFINITY;
        double north = Double.NEGATIVE_INFINITY;
        for (Layer layer : layers.values()) {
            for (Item item : layer.objects()) {
                for (double[] part : item.parts()) {
                    int stride = item.type() == 'P' ? part.length : 2;
                    for (int i = 0; i < part.length; i += stride) {
                        west = Math.min(west, part[i]);
                        east = Math.max(east, part[i]);
                        south = Math.min(south, part[i + 1]);
                        north = Math.max(north, part[i + 1]);
                    }
                }
            }
        }
        double width = ChartMapProperties.MAP_WIDTH / UNITS_PER_METRE;
        double height = ChartMapProperties.MAP_HEIGHT / UNITS_PER_METRE;
        if (west > width / 4 - EAST_OFFSET || east < width * 3 / 4 - EAST_OFFSET
                || north < NORTH_OFFSET - height / 4 || south > NORTH_OFFSET - height * 3 / 4) {
            throw new S57Exception("it does not cover the lake");
        }
    }
}
