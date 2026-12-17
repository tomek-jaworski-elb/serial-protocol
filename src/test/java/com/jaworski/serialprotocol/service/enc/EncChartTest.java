package com.jaworski.serialprotocol.service.enc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.jaworski.serialprotocol.service.enc.S57TestFile.EDGE;
import static com.jaworski.serialprotocol.service.enc.S57TestFile.NODE;
import static com.jaworski.serialprotocol.service.enc.S57TestFile.ref;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@ExtendWith(OutputCaptureExtension.class)
class EncChartTest {

    @TempDir
    Path dir;

    private Path write(String name, byte[] content) throws IOException {
        return Files.write(dir.resolve(name), content);
    }

    private EncChart chart(byte[] content) throws IOException {
        return new EncChart(write("lake.000", content).toString(), dir.resolve("enc-chart.yml"));
    }

    private static JsonNode json(EncChart chart) {
        assertThat(chart.failure()).isEmpty();
        return JsonMapper.shared().readTree(chart.json().orElseThrow());
    }

    @Test
    void theShipsAndTheChartShareOneCoordinateSystem() {
        // SBM and FPSO: position in the ENC file, then in lake metres in chart-script.js (east, north)
        assertThat(EncChart.toLake(new double[]{19.5092385, 53.6077478}, 2)).containsExactly(new double[]{77.07, -97.25}, within(0.2));
        assertThat(EncChart.toLake(new double[]{19.5139805, 53.6074727}, 2)).containsExactly(new double[]{378.3, -191.8}, within(0.2));
    }

    @Test
    void lakeMetresConvertBackToTheirPosition() {
        double[] buoy = {19.5092385, 53.6077478};
        double[] lake = EncChart.toLake(buoy, 2);

        // toLake rounds to a centimetre, about 1.5e-7 degrees
        assertThat(EncChart.toWgs84(lake[0], lake[1])).containsExactly(buoy, within(2e-7));
    }

    @Test
    void objectsCarryWhatThePagesNeed() throws IOException {
        JsonNode json = json(chart(S57TestFile.lake().build()));

        assertThat(json.propertyNames()).containsExactlyInAnyOrder("DEPARE", "BOYLAT", "OBSTRN", "SOUNDG", "PONTON");
        JsonNode buoy = json.at("/BOYLAT/objects/0");
        assertThat(json.at("/BOYLAT/group").asString()).isEqualTo("marks");
        assertThat(buoy.get("type").asString()).isEqualTo("P");
        assertThat(buoy.get("name").asString()).isEqualTo("Próba");
        assertThat(buoy.get("colour").asString()).isEqualTo("3,1");
        assertThat(buoy.at("/parts/0/0").asDouble()).isEqualTo(174.19);
        assertThat(buoy.at("/parts/0/1").asDouble()).isEqualTo(-202.78, within(0.011));
        assertThat(json.at("/DEPARE/objects/0/depth").asDouble()).isEqualTo(2);
        assertThat(json.at("/DEPARE/objects/0/parts").size()).isEqualTo(2);
        assertThat(json.at("/SOUNDG/objects/0/parts/1/2").asDouble()).isEqualTo(0.6);
        // no scale limit in the file: always drawn
        assertThat(json.at("/PONTON/objects/0").has("max")).isFalse();
        assertThat(json.at("/PONTON/objects/0").has("nameMax")).isFalse();
    }

    @Test
    void scaleLimitsAreDividedByTheShippedCoefficient() throws IOException {
        JsonNode json = json(chart(S57TestFile.lake().build()));

        assertThat(json.at("/BOYLAT/objects/0/max").asInt()).isEqualTo(3998);
        assertThat(json.at("/SOUNDG/objects/0/max").asInt()).isEqualTo(2998);
        // an underwater obstruction (499 in the file) appears together with the buoys
        assertThat(json.at("/OBSTRN/objects/0/max").asInt()).isEqualTo(3998);
    }

    @Test
    void theConfigFileOverridesValuesOneByOne() throws IOException {
        Files.writeString(dir.resolve("enc-chart.yml"), "groups:\n  soundings: 0.8\n  names: 1\n");
        JsonNode json = json(chart(S57TestFile.lake().build()));

        assertThat(json.at("/SOUNDG/objects/0/max").asInt()).isEqualTo(1874);
        assertThat(json.at("/BOYLAT/objects/0/nameMax").asInt()).isEqualTo(1999);
        assertThat(json.at("/BOYLAT/objects/0/max").asInt()).isEqualTo(3998);
    }

    @Test
    void aMistakeInTheConfigFileCostsOnlyThatValue(CapturedOutput output) throws IOException {
        Files.writeString(dir.resolve("enc-chart.yml"), "detail: 0,7\ngroups:\n  marks: 0\n  soundings: 1\n  bouys: 1\n");
        JsonNode json = json(chart(S57TestFile.lake().build()));

        assertThat(json.at("/BOYLAT/objects/0/max").asInt()).isEqualTo(3998);
        assertThat(json.at("/SOUNDG/objects/0/max").asInt()).isEqualTo(1499);
        assertThat(output).contains("detail must be a number above 0 and up to 10 (with a dot), was '0,7'")
                .contains("groups.marks must be").contains("'groups.bouys' is not a known setting");
    }

    @Test
    void brokenYamlLeavesTheShippedValues(CapturedOutput output) throws IOException {
        Files.writeString(dir.resolve("enc-chart.yml"), "detail: [0.5\n  : {");
        JsonNode json = json(chart(S57TestFile.lake().build()));

        assertThat(json.at("/BOYLAT/objects/0/max").asInt()).isEqualTo(3998);
        assertThat(output).contains("are ignored, the shipped ones are used");
    }

    @Test
    void noFileMeansNoChartAndNoComplaint(CapturedOutput output) {
        for (String file : new String[]{null, "", "  "}) {
            EncChart chart = new EncChart(file, dir.resolve("enc-chart.yml"));
            assertThat(chart.json()).isEmpty();
            assertThat(chart.failure()).isEmpty();
        }
        assertThat(output).doesNotContain("ENC chart");
    }

    @Test
    void aBadFileIsReportedAndNeverThrows(CapturedOutput output) throws IOException {
        assertThat(chart(new byte[0]).failure()).get().asString().contains("not an S-57 chart");
        assertThat(chart(new byte[EncChart.MAX_FILE_BYTES + 1]).failure()).get().asString().contains("larger than 10 MB");
        assertThat(new EncChart(dir.resolve("missing.000").toString(), dir).failure()).get().asString().contains("not a readable regular file");
        assertThat(new EncChart(dir.toString(), dir).failure()).get().asString().contains("not a readable regular file");
        assertThat(new EncChart("a\0b", dir).failure()).get().asString().contains("not a valid path");

        // a good chart of another place
        byte[] elsewhere = new S57TestFile().node(NODE, 1, 18.6, 54.4).feature(17, S57Reader.POINT, Map.of(), ref(NODE, 1)).build();
        EncChart chart = chart(elsewhere);
        assertThat(chart.json()).isEmpty();
        assertThat(chart.failure()).get().asString().contains("does not cover the lake");
        assertThat(output).contains("ENC chart").contains("the map image stays").contains("CHART_ENC_FILE");
    }

    @Test
    void aDepthThePagesCannotDrawIsReportedAtStartUp() throws IOException {
        S57TestFile noFactor = S57TestFile.lake();
        noFactor.soundingFactor = 0;
        assertThat(chart(noFactor.build()).failure()).get().asString().contains("a sounding has no depth");

        byte[] flat = S57TestFile.lake().node(NODE, 9, 19.5, 53.6).feature(129, S57Reader.POINT, Map.of(), ref(NODE, 9)).build();
        assertThat(chart(flat).failure()).get().asString().contains("a sounding has no depth");

        byte[] notANumber = S57TestFile.lake().feature(86, S57Reader.POINT, Map.of(179, "NaN"), ref(NODE, 2)).build();
        assertThat(chart(notANumber).failure()).get().asString().contains("attribute 179 is not a number: 'NaN'");
    }

    @Test
    void objectsWithAGeometryThePagesDoNotDrawAreLogged(CapturedOutput output) throws IOException {
        json(chart(S57TestFile.lake().build()));
        assertThat(output).doesNotContain("no drawing for these objects");

        json(chart(S57TestFile.lake().feature(86, S57Reader.AREA, Map.of(), ref(EDGE, 3))
                .feature(98, S57Reader.POINT, Map.of(), ref(NODE, 2)).build()));
        assertThat(output).contains("no drawing for these objects").contains("{OBSTRN/A=1, PYLONS/P=1}");
    }

    @Test
    void theETagFollowsTheContent() throws IOException {
        EncChart first = chart(S57TestFile.lake().build());
        EncChart again = chart(S57TestFile.lake().build());
        Files.writeString(dir.resolve("enc-chart.yml"), "detail: 1\n");
        EncChart other = chart(S57TestFile.lake().build());

        assertThat(again.eTag()).isEqualTo(first.eTag());
        assertThat(other.eTag()).isNotEqualTo(first.eTag());
    }

    /** See {@link S57ReaderTest}: {@code -Denc.file=<path to XX6ILAWA.000>}. */
    @Test
    @EnabledIfSystemProperty(named = "enc.file", matches = ".+")
    void theRealChartIsAccepted() {
        JsonNode json = json(new EncChart(System.getProperty("enc.file"), dir.resolve("enc-chart.yml")));

        assertThat(json.at("/BOYLAT/objects").size()).isEqualTo(24);
        assertThat(json.at("/OBSTRN/objects").size()).isEqualTo(4);
        assertThat(json.at("/LIGHTS/objects").size()).isEqualTo(97);
    }
}
