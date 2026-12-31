package com.jaworski.serialprotocol.nmea;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jaworski.serialprotocol.configuration.ShipHullProperties;
import com.jaworski.serialprotocol.configuration.ShipHullProperties.Hull;
import com.jaworski.serialprotocol.dto.ModelTrackDTO;
import com.jaworski.serialprotocol.dto.Models;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(60)
class NmeaOutputTest {

    private static final Map<Integer, Integer> PORTS = Map.of(1, 19116, 2, 19115, 3, 19114, 4, 19113, 5, 19112, 6, 19111);
    private static final int WARTA = 1;
    private static final int BLUE_LADY = 2;
    private static final int CHERRY_LADY = 4;
    private static final int KOLOBRZEG = 5;
    private static final Instant START = Instant.parse("2024-05-27T07:43:06.870Z");
    private static final Map<Integer, Hull> HULLS = Map.of(
            1, new Hull(12.21, 2.0, 0.0, 2.0), 2, new Hull(13.78, 2.38, 0.0, 2.0), 3, new Hull(11.55, 1.8, 0.0, 2.0),
            4, new Hull(15.5, 1.79, 0.0, 2.0), 5, new Hull(10.98, 1.78, 1.0, 2.0), 6, new Hull(16.43, 2.23, 0.0, 2.0));

    private final Logger log = (Logger) LoggerFactory.getLogger(NmeaClient.class.getPackageName());
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    private Instant now = START;
    private NmeaOutput output;

    @BeforeEach
    void captureLog() {
        logged.list = new CopyOnWriteArrayList<>();
        logged.start();
        log.addAppender(logged);
    }

    @AfterEach
    void stop() {
        if (output != null) {
            output.stop();
        }
        log.detachAppender(logged);
    }

    @Test
    void aShipIsTheOwnShipOnItsPortAndATargetOnTheOthers() throws Exception {
        start(false);
        try (Socket own = connect(WARTA); Socket other = connect(BLUE_LADY)) {
            waitForClients(2);
            output.publish(frame(WARTA));

            List<String> ownLines = read(own, 5);
            assertThat(ownLines.get(0)).startsWith("$GPRMC,074306.87,A,5336.42430,N,01930.68260,E,2.25,,270524,,,A*");
            assertThat(ownLines.get(1)).isEqualTo("$GPHDT,82.9,T*06");
            assertThat(ownLines.get(2)).startsWith("!AIVDO,1,1,,A,12vg20@");
            assertThat(ownLines.get(3)).isEqualTo("!AIVDO,2,1,1,A,52vg20H000000000001L59@4000000000000001S0h61140Ht00000000000,0*7B");
            assertThat(read(other, 3)).allMatch(line -> line.startsWith("!AIVDM,"));
        }
    }

    @Test
    void theHullIsMeasuredFromTheReportedPosition() throws Exception {
        start(false);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(KOLOBRZEG));

            // Kolobrzeg is shifted to the stern: 4 m to the bow, 7 m to the stern
            assertThat(read(client, 3).get(1)).isEqualTo("!AIVDM,2,1,5,A,52vg21H000000000000dtht99`DL00000000001S0P71140Ht00000000000,0*14");
        }
    }

    /** Kolobrzeg is 1:16, the others are 1:24: 11 kn is 2.75 kn on the lake, not 2.25. */
    @ParameterizedTest
    @EnumSource(Models.class)
    void theSpeedIsScaledByTheShipsOwnModelScale(Models ship) throws Exception {
        start(false);
        try (Socket client = connect(ship.getId())) {
            waitForClients(1);
            output.publish(frame(ship.getId()));

            assertThat(read(client, 1).getFirst()).contains(ship == Models.KOLOBRZEG ? ",E,2.75,," : ",E,2.25,,");
        }
    }

    @Test
    void fullScaleSpeedIsASetting() throws Exception {
        start(true);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(WARTA));

            assertThat(read(client, 1).getFirst()).contains(",E,11.00,,");
        }
    }

    @Test
    void aProgramThatNeverReadsIsDisconnectedAndTheNextOneIsServed() throws Exception {
        start(false);
        try (Socket stuck = connect(WARTA)) {
            waitForClients(1);
            while (output.clientCount() > 0) {
                output.publish(frame(WARTA));
            }
            assertThat(stuck.isClosed()).isFalse();
            assertThat(waitForLog("it does not take the data")).contains("disconnected");
        }
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(WARTA));
            assertThat(read(client, 1).getFirst()).startsWith("$GPRMC");
        }
    }

    @Test
    void connectingAndLeavingAreLoggedWithWhatIsKnownAboutTheProgram() throws Exception {
        start(false);
        String address;
        try (Socket client = connect(WARTA)) {
            address = "127.0.0.1:" + client.getLocalPort() + " on port " + PORTS.get(WARTA) + " (Warta)";
            waitForClients(1);
            assertThat(waitForLog("connected:")).contains(address + ", 1 connected to this port");
            client.getOutputStream().write("$ECAPB,A*00\r\nforged line".getBytes(StandardCharsets.US_ASCII));
            output.publish(frame(WARTA));
            assertThat(read(client, 5)).hasSize(5);
        }
        waitForClients(0);
        assertThat(waitForLog("closed by the program: " + address)).contains("disconnected after 0:00:0", "sent 5 sentences (",
                "received 24 bytes, first: $ECAPB,A*00 forged line").doesNotContain("\n");
    }

    @Test
    void theApplicationStoppingIsLoggedForEveryProgram() throws Exception {
        start(false);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.stop();
            assertThat(client.isConnected()).isTrue();
            assertThat(waitForLog("the application stops")).contains("disconnected");
        }
    }

    /** The name in logback-spring.xml is only text: after a move of the package the file would silently stay empty. */
    @Test
    void theProductionLogFileIsFedByThisPackage() throws Exception {
        assertThat(new ClassPathResource("logback-spring.xml").getContentAsString(StandardCharsets.UTF_8))
                .containsPattern("<logger name=\"" + NmeaClient.class.getPackageName().replace(".", "\\.")
                        + "\">\\s*<appender-ref ref=\"NMEA-FILE\"/>");
    }

    /** The heading sent must be the one /chart draws (D3), and the mile of /tracks is that of the 1:24 lake chart. */
    @Test
    void theHeadingCorrectionAndTheScaleAreThoseOfTheChart() throws Exception {
        assertThat(new ClassPathResource("static/js/common/ship-geometry.js").getContentAsString(StandardCharsets.UTF_8))
                .contains("const ANGLE_CORRECTION = 9;", "const MODEL_SCALE = 24;");
    }

    @Test
    void aBusyPortCostsOnlyItsOwnShip() throws Exception {
        try (ServerSocket busy = new ServerSocket(PORTS.get(BLUE_LADY))) {
            start(false);
            assertThat(waitForLog("cannot use port " + busy.getLocalPort())).contains("Blue Lady");
            try (Socket before = connect(WARTA); Socket after = connect(CHERRY_LADY)) {
                waitForClients(2);
                output.publish(frame(BLUE_LADY));
                assertThat(read(before, 1).getFirst()).startsWith("!AIVDM");
                assertThat(read(after, 1).getFirst()).startsWith("!AIVDM");
            }
        }
    }

    /** 0.3 m north and 0.4 m west a second is course 306.87 in the lake grid, 295.0 true; the hull turns 60 degrees a minute. */
    @Test
    void aMovingShipGetsCourseAndTurnAndItsNameOnlyEvery30Seconds() throws Exception {
        start(false);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            for (int second : new int[]{0, 1, 2, 3, 4, 5, 29, 30}) {
                now = START.plusSeconds(second);
                output.publish(frame(WARTA, -200 + 0.3f * second, 200 - 0.4f * second, 85.7 + second));
            }

            List<String> lines = read(client, 5 + 6 * 3 + 5);
            assertThat(lines).allMatch(line -> line.length() <= 80); // 82 with CR LF
            assertThat(lines.get(0)).contains(",2.25,,270524,");
            assertThat(lines.get(5 + 4 * 3)).startsWith("$GPRMC,074311.87,").contains(",2.25,295.0,270524,");
            assertThat(lines.get(5 + 4 * 3 + 2)).isEqualTo("!AIVDO,1,1,,A,12vg20@9@FQID=VNc9VKQRhF0000,0*58");
            assertThat(lines.stream().filter(line -> line.startsWith("!AIVDO,2,1"))).hasSize(2);
            assertThat(lines.get(3)).startsWith("!AIVDO,2,1");
            assertThat(lines.get(26)).startsWith("!AIVDO,2,1");
        }
    }

    @Test
    void aPositionFarFromTheLakeIsNotSent() throws Exception {
        start(false);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(WARTA, 1e16f, 200, 85.7));
            output.publish(frame(WARTA, -200, -1e16f, 85.7));
            output.publish(frame(WARTA));
            assertThat(read(client, 1).getFirst()).startsWith("$GPRMC,074306.87,A,5336.42430,N,01930.68260,E,");
        }
    }

    @Test
    void theSeventeenthProgramOnAPortIsRefused() throws Exception {
        start(false);
        List<Socket> sockets = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) {
                sockets.add(connect(WARTA));
            }
            waitForClients(16);
            sockets.add(connect(WARTA));
            assertThat(sockets.getLast().getInputStream().read()).isEqualTo(-1);
            assertThat(waitForLog("refused")).contains("16 are already connected for Warta");
            assertThat(output.clientCount()).isEqualTo(16);
        } finally {
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }

    @Test
    void theSettingDecidesWhetherThePortsOpen() {
        assertThat(output(true, false).isAutoStartup()).isTrue();
        assertThat(output(false, false).isAutoStartup()).isFalse();
    }

    @Test
    void theOutputCanBeStartedAgain() throws Exception {
        start(false);
        output.stop();
        output.start();
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(WARTA));
            assertThat(read(client, 1).getFirst()).startsWith("$GPRMC");
        }
        assertThat(logged.list).noneMatch(event -> event.getFormattedMessage().contains("accept error"));
    }

    @Test
    void aFrameOfAnUnknownShipOrAStoppedOutputIsIgnored() throws Exception {
        start(false);
        try (Socket client = connect(WARTA)) {
            waitForClients(1);
            output.publish(frame(-1));
            output.publish(frame(WARTA));
            assertThat(read(client, 1).getFirst()).startsWith("$GPRMC");
        }
        output.stop();
        output.publish(frame(WARTA));
    }

    private void start(boolean fullScaleSpeed) {
        output = output(true, fullScaleSpeed);
        output.start();
    }

    private NmeaOutput output(boolean enabled, boolean fullScaleSpeed) {
        return new NmeaOutput(new NmeaOutputProperties(enabled, PORTS, fullScaleSpeed), new ShipHullProperties(HULLS),
                ((InstantSource) () -> now).withZone(ZoneOffset.UTC));
    }

    private static Socket connect(int ship) throws IOException {
        return new Socket(InetAddress.getLoopbackAddress(), PORTS.get(ship));
    }

    private void waitForClients(int count) throws InterruptedException {
        while (output.clientCount() != count) {
            Thread.sleep(5);
        }
    }

    private String waitForLog(String text) throws InterruptedException {
        while (true) {
            for (ILoggingEvent event : logged.list) {
                if (event.getFormattedMessage().contains(text)) {
                    return event.getFormattedMessage();
                }
            }
            Thread.sleep(5);
        }
    }

    private static List<String> read(Socket socket, int count) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            lines.add(reader.readLine());
        }
        return lines;
    }

    private static ModelTrackDTO frame(int ship) {
        return frame(ship, -200.09f, 200.25f, 85.7);
    }

    private static ModelTrackDTO frame(int ship, float north, float east, double heading) {
        return ModelTrackDTO.builder().modelName(ship).positionX(north).positionY(east)
                .speed(11.0).heading(heading).gpsQuality(0.02).isCRCValid(true).build();
    }
}
