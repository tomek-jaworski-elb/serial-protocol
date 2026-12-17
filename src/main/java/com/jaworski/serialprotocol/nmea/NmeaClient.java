package com.jaworski.serialprotocol.nmea;

import jdk.net.ExtendedSocketOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One program connected to a port of {@link NmeaOutput}. Its connection and its end are logged with everything TCP
 * tells about it; the whole package also goes to {@code logs/nmea.log} (logback-spring.xml).
 */
final class NmeaClient {

    private static final Logger LOG = LoggerFactory.getLogger(NmeaClient.class);
    private static final AtomicLong NUMBERS = new AtomicLong();
    private static final int MAX_WAITING_MESSAGES = 64;
    /** Small, so that a device that left the network fills it in about a minute instead of a quarter of an hour. */
    private static final int SEND_BUFFER_BYTES = 8 * 1024;
    private static final int MAX_LOGGED_TEXT = 82;

    private final long number = NUMBERS.incrementAndGet();
    private final long connectedAt = System.nanoTime();
    private final BlockingQueue<String> waiting = new ArrayBlockingQueue<>(MAX_WAITING_MESSAGES);
    private final AtomicBoolean ended = new AtomicBoolean();
    private final AtomicLong sentSentences = new AtomicLong();
    private final AtomicLong sentBytes = new AtomicLong();
    private final AtomicLong receivedBytes = new AtomicLong();
    private final Socket socket;
    private final String shipName;
    private final Consumer<NmeaClient> onEnd;
    private volatile String hostName = "name unknown";
    private volatile String firstText = "";

    NmeaClient(Socket socket, String shipName, Consumer<NmeaClient> onEnd) {
        this.socket = socket;
        this.shipName = shipName;
        this.onEnd = onEnd;
    }

    void start(int clientsOnPort) {
        LOG.info("NMEA client #{} connected: {}, {} connected to this port", number, this, clientsOnPort);
        try {
            // Keep-alive finds a lost device while no ship sends; the small buffer finds it while they do.
            socket.setKeepAlive(true);
            socket.setOption(ExtendedSocketOptions.TCP_KEEPIDLE, 30);
            socket.setOption(ExtendedSocketOptions.TCP_KEEPINTERVAL, 10);
            socket.setOption(ExtendedSocketOptions.TCP_KEEPCOUNT, 3);
            socket.setSendBufferSize(SEND_BUFFER_BYTES);
        } catch (IOException | UnsupportedOperationException e) {
            end("the connection broke (" + e.getMessage() + ")");
            return;
        }
        Thread.ofVirtual().name("nmea-write-" + number).start(this::writeLoop);
        Thread.ofVirtual().name("nmea-read-" + number).start(this::readLoop);
        Thread.ofVirtual().name("nmea-name-" + number).start(this::findHostName);
    }

    /** Never waits: a program that does not keep up is disconnected. */
    void send(String message) {
        if (!waiting.offer(message)) {
            end("it does not take the data, " + MAX_WAITING_MESSAGES + " messages are waiting");
        }
    }

    /** Only the first reason counts and is logged; closing the socket makes both loops end. */
    void end(String reason) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        onEnd.accept(this);
        Duration time = Duration.ofNanos(System.nanoTime() - connectedAt);
        LOG.info("NMEA client #{} disconnected after {}:{}:{}, {}: {} ({}), sent {} sentences ({} bytes), received {} bytes{}",
                number, time.toHours(), twoDigits(time.toMinutesPart()), twoDigits(time.toSecondsPart()), reason, this, hostName,
                sentSentences, sentBytes, receivedBytes, firstText.isEmpty() ? "" : ", first: " + firstText);
        try {
            socket.close();
        } catch (IOException e) {
            LOG.debug("NMEA client #{} close: {}", number, e.getMessage());
        }
    }

    private void writeLoop() {
        try {
            OutputStream out = socket.getOutputStream();
            while (!ended.get()) {
                // the timeout lets this thread end after the socket was closed elsewhere
                String message = waiting.poll(1, TimeUnit.SECONDS);
                if (message != null) {
                    byte[] bytes = message.getBytes(StandardCharsets.US_ASCII);
                    out.write(bytes);
                    sentBytes.addAndGet(bytes.length);
                    sentSentences.addAndGet(message.lines().count());
                }
            }
        } catch (IOException e) {
            end("the connection broke (" + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end("interrupted");
        }
    }

    /** What a program sends is not used, only counted; the end of the stream is how its leaving is noticed. */
    private void readLoop() {
        byte[] buffer = new byte[1024];
        try {
            InputStream in = socket.getInputStream();
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                if (receivedBytes.getAndAdd(n) == 0) {
                    firstText = printable(new String(buffer, 0, n, StandardCharsets.US_ASCII));
                }
            }
            end("closed by the program");
        } catch (IOException e) {
            end("the connection broke (" + e.getMessage() + ")");
        }
    }

    /** The name in the DNS of the local network, if it has one. May take seconds, hence a thread of its own. */
    private void findHostName() {
        String name = printable(socket.getInetAddress().getCanonicalHostName());
        if (!name.equals(socket.getInetAddress().getHostAddress())) {
            hostName = name;
            LOG.info("NMEA client #{} is called {}", number, name);
        }
    }

    /** One line of plain text: a program must not be able to write lines of its own into the log. */
    static String printable(String text) {
        String line = text.strip().replaceAll("[^\\x20-\\x7E]+", " ");
        return line.length() > MAX_LOGGED_TEXT ? line.substring(0, MAX_LOGGED_TEXT) : line;
    }

    private static String twoDigits(int value) {
        return value < 10 ? "0" + value : Integer.toString(value);
    }

    @Override
    public String toString() {
        return socket.getInetAddress().getHostAddress() + ":" + socket.getPort() + " on port " + socket.getLocalPort()
                + " (" + shipName + ")";
    }
}
