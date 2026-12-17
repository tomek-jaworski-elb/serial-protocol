package com.jaworski.serialprotocol.service.enc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.jaworski.serialprotocol.service.enc.S57TestFile.CONNECTED_NODE;
import static com.jaworski.serialprotocol.service.enc.S57TestFile.EDGE;
import static com.jaworski.serialprotocol.service.enc.S57TestFile.ref;
import static com.jaworski.serialprotocol.service.enc.S57TestFile.reversed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S57ReaderTest {

    @Test
    void anAreaIsItsOuterRingAndItsHole() throws S57Exception {
        var area = S57Reader.read(S57TestFile.lake().build()).getFirst();

        assertThat(area.objectClass()).isEqualTo(42);
        assertThat(area.primitive()).isEqualTo(S57Reader.AREA);
        assertThat(area.attributes()).isEqualTo(Map.of(87, "2", 88, "3"));
        // edge 1 forwards, edge 2 backwards; the shared nodes appear once
        assertThat(area.parts()).hasSize(2);
        assertThat(area.parts().get(0)).containsExactly(19.509, 53.612, 19.523, 53.612, 19.523, 53.6005, 19.509, 53.6005, 19.509, 53.612);
        assertThat(area.parts().get(1)).containsExactly(19.512, 53.606, 19.513, 53.606, 19.513, 53.607, 19.512, 53.606);
    }

    @Test
    void pointsSoundingsAndAttributesAreRead() throws S57Exception {
        var features = S57Reader.read(S57TestFile.lake().build());

        assertThat(features).hasSize(6);
        assertThat(features.get(1).attributes()).containsEntry(116, "Próba").containsEntry(75, "3,1");
        assertThat(features.get(1).parts()).singleElement().isEqualTo(new double[]{19.511, 53.607});
        assertThat(features.get(3).parts()).containsExactly(new double[]{19.515, 53.604, 3.4}, new double[]{19.516, 53.604, 0.6});
    }

    @Test
    void aLineOfSeveralEdgesIsJoinedAndAGapStartsANewPart() throws S57Exception {
        byte[] file = new S57TestFile()
                .node(CONNECTED_NODE, 1, 1, 10).node(CONNECTED_NODE, 2, 2, 10).node(CONNECTED_NODE, 3, 3, 10)
                .node(CONNECTED_NODE, 4, 4, 10).node(CONNECTED_NODE, 5, 5, 10)
                .edge(1, 1, 2).edge(2, 3, 2).edge(3, 4, 5)
                .feature(85, S57Reader.LINE, Map.of(), ref(EDGE, 1), reversed(2), ref(EDGE, 3))
                .build();

        assertThat(S57Reader.read(file).getFirst().parts())
                .containsExactly(new double[]{1, 10, 2, 10, 3, 10}, new double[]{4, 10, 5, 10});
    }

    @Test
    void everyTruncationIsReported() {
        byte[] whole = S57TestFile.lake().build();
        for (int length = 0; length < whole.length; length++) {
            byte[] cut = Arrays.copyOf(whole, length);
            assertThatThrownBy(() -> S57Reader.read(cut)).as("cut to %d bytes", length).isInstanceOf(S57Exception.class);
        }
    }

    @Test
    void aDamagedByteNeverEscapesAsAnotherException() {
        byte[] whole = S57TestFile.lake().build();
        for (int i = 0; i < whole.length; i++) {
            for (int value : new int[]{0, 0x1e, 0x1f, '9', 0xff}) {
                byte[] damaged = whole.clone();
                damaged[i] = (byte) value;
                try {
                    S57Reader.read(damaged);
                } catch (S57Exception e) {
                    assertThat(e.getMessage()).isNotBlank();
                }
            }
        }
    }

    @Test
    void otherFilesAreRefusedWithTheReason() {
        assertThatThrownBy(() -> S57Reader.read("hello, this is certainly not a chart".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(S57Exception.class).hasMessageContaining("not an S-57 chart");

        S57TestFile update = S57TestFile.lake();
        update.updateFlag = 2;
        assertThatThrownBy(() -> S57Reader.read(update.build())).hasMessageContaining("update file");

        S57TestFile otherDatum = S57TestFile.lake();
        otherDatum.datum = 1;
        assertThatThrownBy(() -> S57Reader.read(otherDatum.build())).hasMessageContaining("WGS84");
    }

    @Test
    void sharedEdgesCannotMultiplyWithoutLimit() {
        double[] line = new double[2000];
        Arrays.setAll(line, i -> i % 2 == 0 ? 19.5 : 53.6);
        S57TestFile.Ref[] refs = new S57TestFile.Ref[1100];
        Arrays.fill(refs, ref(EDGE, 1));
        byte[] file = new S57TestFile().node(CONNECTED_NODE, 1, 19.5, 53.6).edge(1, 1, 1, Arrays.copyOf(line, 1200))
                .feature(85, S57Reader.LINE, Map.of(), refs).feature(85, S57Reader.LINE, Map.of(), refs).build();

        assertThatThrownBy(() -> S57Reader.read(file)).isInstanceOf(S57Exception.class).hasMessageContaining("positions");
    }

    /** The real chart is not in the repository: {@code -Denc.file=<path to XX6ILAWA.000>}. */
    @Test
    @EnabledIfSystemProperty(named = "enc.file", matches = ".+")
    void theRealChartHasTheObjectsGdalFinds() throws Exception {
        List<S57Reader.Feature> features = S57Reader.read(Files.readAllBytes(Path.of(System.getProperty("enc.file"))));

        // GDAL 3.12.4 counts every sounding as an object: 2209 with depths, 515 without
        long objects = features.stream().mapToLong(f -> f.objectClass() == 129 ? f.parts().size() : 1).sum();
        assertThat(objects).isIn(2209L, 515L);
        assertThat(features).filteredOn(f -> f.primitive() == S57Reader.AREA)
                .allSatisfy(f -> assertThat(f.parts()).allSatisfy(ring -> {
                    assertThat(ring[0]).isEqualTo(ring[ring.length - 2]);
                    assertThat(ring[1]).isEqualTo(ring[ring.length - 1]);
                }));
    }
}
