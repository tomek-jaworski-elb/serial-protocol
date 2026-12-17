package com.jaworski.serialprotocol.nmea;

import com.jaworski.serialprotocol.configuration.ShipHullProperties;
import com.jaworski.serialprotocol.dto.ModelTrackDTO;
import com.jaworski.serialprotocol.dto.Models;
import com.jaworski.serialprotocol.service.enc.EncChart;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

/**
 * Sends the ships to chart programs (OpenCPN, qtVlm, SEAiq Pilot) as NMEA 0183 and AIS over TCP. Every ship has a port
 * ({@code nmea.output.ports}): there it is the own ship and the other five are AIS targets.
 *
 * <p>The ports only send and have no login. A program that does not keep up is disconnected, so it can never hold up
 * the ingest. The last position of a silent ship is not repeated: the program then shows the loss itself.</p>
 */
@Component
@RequiredArgsConstructor
public class NmeaOutput implements SmartLifecycle {

    private static final int MAX_CLIENTS_PER_PORT = 16;
    private static final Duration SHIP_DATA_INTERVAL = Duration.ofSeconds(30);
    /** Keeps a lasting error, such as too many open files, from flooding the log. */
    private static final Duration ACCEPT_RETRY = Duration.ofSeconds(1);
    private static final Logger LOG = LoggerFactory.getLogger(NmeaOutput.class);

    /** The models are 1:24 and report full-scale knots; by Froude's law speed scales with the root of the length. */
    private static final double SPEED_SCALE = Math.sqrt(24);
    /** The lake grid is turned by this many degrees from true north (docs/nmea-output-research.md, 5.1). */
    private static final double GRID_TURN = 11.85;
    /** What /chart adds to the reported heading to draw it in the lake grid (common/ship-geometry.js). */
    private static final double CHART_HEADING_CORRECTION = 9;
    /** AIS calls a position accurate when it is within 10 m. */
    private static final double ACCURATE_METRES = 10;
    /** The lake is far smaller. A position beyond this is a broken or forged frame and would not fit the sentences. */
    private static final double MAX_LAKE_METRES = 10_000;

    private final NmeaOutputProperties props;
    private final ShipHullProperties hulls;
    private final Clock clock;

    private final Map<Models, ShipTrack> tracks = new EnumMap<>(Models.class);
    private final Map<Models, Instant> shipDataSent = new EnumMap<>(Models.class);
    private final Map<Models, Set<NmeaClient>> clients = new ConcurrentHashMap<>();
    private final List<ServerSocket> servers = new CopyOnWriteArrayList<>();
    private final List<Thread> acceptors = new CopyOnWriteArrayList<>();
    private volatile boolean running = false;

    /** A port that cannot be opened is logged and skipped: the output is an extra and must not stop the application. */
    @Override
    public void start() {
        running = true;
        for (Models ship : Models.values()) {
            int port = props.ports().get(ship.getId());
            clients.put(ship, ConcurrentHashMap.newKeySet());
            try {
                ServerSocket server = new ServerSocket();
                servers.add(server);
                server.bind(new InetSocketAddress(port));
                acceptors.add(Thread.ofVirtual().name("nmea-" + port).start(() -> acceptLoop(ship, server)));
                LOG.info("NMEA output for {} started on :{}", ship.getName(), port);
            } catch (IOException e) {
                LOG.error("NMEA output for {} cannot use port {}: {}", ship.getName(), port, e.getMessage());
            }
        }
    }

    /** Called for every frame with a valid checksum; never waits for a client. */
    public synchronized void publish(ModelTrackDTO dto) {
        Models ship = Models.fromId(dto.getModelName());
        if (!running || ship == null || Math.max(Math.abs(dto.getPositionX()), Math.abs(dto.getPositionY())) > MAX_LAKE_METRES) {
            return;
        }
        NmeaSentences.Fix fix = fix(ship, dto);
        String own = NmeaSentences.rmc(fix) + NmeaSentences.hdt(fix) + NmeaSentences.position("VDO", fix);
        String other = NmeaSentences.position("VDM", fix);
        Instant sent = shipDataSent.get(ship);
        if (sent == null || Duration.between(sent, fix.time()).abs().compareTo(SHIP_DATA_INTERVAL) >= 0) {
            shipDataSent.put(ship, fix.time());
            own += NmeaSentences.shipData("VDO", ship.getId(), aisName(ship), hull(ship));
            other += NmeaSentences.shipData("VDM", ship.getId(), aisName(ship), hull(ship));
        }
        for (Map.Entry<Models, Set<NmeaClient>> port : clients.entrySet()) {
            String message = port.getKey() == ship ? own : other;
            port.getValue().forEach(client -> client.send(message));
        }
    }

    private NmeaSentences.Fix fix(Models ship, ModelTrackDTO dto) {
        Instant now = clock.instant();
        // positionX is north, positionY is east
        ShipTrack track = tracks.computeIfAbsent(ship, s -> new ShipTrack());
        track.add(now, dto.getPositionX(), dto.getPositionY(), dto.getHeading());
        double[] lonLat = EncChart.toWgs84(dto.getPositionY(), dto.getPositionX());
        double knots = Math.abs(dto.getSpeed()) / (props.fullScaleSpeed() ? 1 : SPEED_SCALE);
        return new NmeaSentences.Fix(ship.getId(), now, lonLat[1], lonLat[0], knots,
                circle(track.gridCourse() - GRID_TURN),
                circle(dto.getHeading() + CHART_HEADING_CORRECTION - GRID_TURN),
                track.turn(), dto.getGpsQuality() <= ACCURATE_METRES);
    }

    /** From the reported position to the edges; a positive shift moves the hull towards the stern (ship-hulls.yml). */
    private NmeaSentences.Hull hull(Models ship) {
        ShipHullProperties.Hull hull = hulls.hulls().get(ship.getId());
        double middle = hull.length() / 2;
        double shift = hull.shift() * hull.length() / 10;
        int side = (int) Math.round(hull.width() / 2);
        return new NmeaSentences.Hull((int) Math.max(Math.round(middle - shift), 0),
                (int) Math.max(Math.round(middle + shift), 0), side, side);
    }

    /** AIS text has no Polish letters and no lower case. */
    static String aisName(Models ship) {
        return ship.getName().replace('ł', 'l').toUpperCase(Locale.ROOT);
    }

    private static double circle(double degrees) {
        return (degrees % 360 + 360) % 360;
    }

    private void acceptLoop(Models ship, ServerSocket server) {
        Set<NmeaClient> connected = clients.get(ship);
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                if (connected.size() >= MAX_CLIENTS_PER_PORT) {
                    LOG.warn("NMEA client {} refused, {} are already connected for {}",
                            socket.getRemoteSocketAddress(), MAX_CLIENTS_PER_PORT, ship.getName());
                    socket.close();
                    continue;
                }
                NmeaClient client = new NmeaClient(socket, ship.getName(), connected::remove);
                connected.add(client);
                client.start(connected.size());
            } catch (IOException e) {
                if (!server.isClosed()) {
                    LOG.warn("NMEA accept error: {}", e.getMessage());
                    LockSupport.parkNanos(ACCEPT_RETRY.toNanos());
                }
            }
        }
    }

    int clientCount() {
        return clients.values().stream().mapToInt(Set::size).sum();
    }

    @Override
    public void stop() {
        running = false;
        for (ServerSocket server : servers) {
            try {
                server.close();
            } catch (IOException e) {
                LOG.warn("NMEA shutdown issue: {}", e.getMessage());
            }
        }
        servers.clear();
        waitForAcceptors();
        clients.values().forEach(connected -> connected.forEach(client -> client.end("the application stops")));
        LOG.info("NMEA output stopped");
    }

    /** The system frees a port only when accept() has returned; a start right after the stop would find it taken. */
    private void waitForAcceptors() {
        try {
            for (Thread acceptor : acceptors) {
                acceptor.join(ACCEPT_RETRY.multipliedBy(2));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        acceptors.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return props.enabled();
    }
}
