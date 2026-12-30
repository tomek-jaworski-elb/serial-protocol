package com.jaworski.serialprotocol.service.impl;

import com.jaworski.serialprotocol.serial.SessionType;
import com.jaworski.serialprotocol.service.WSSessionManager;
import com.jaworski.serialprotocol.service.WebSocketPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;

@Service
public class WebSocketPublisherImpl implements WebSocketPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketPublisherImpl.class);
    /** Messages waiting per client; a client further behind loses its oldest ones. */
    private static final int BACKLOG_LIMIT = 256;
    private final WSSessionManager wsSessionManager;

    public WebSocketPublisherImpl(WSSessionManager wsSessionManager) {
      this.wsSessionManager = wsSessionManager;
    }

  @Override
    public void publishForAllClients(String message) {
        wsSessionManager.getWebSocketSessions().values().stream()
                .filter(Objects::nonNull)
                .filter(WebSocketSession::isOpen)
                .forEach(session -> enqueue(session, () -> message));
    }

    @Override
    public void publishForAllClients(String message, SessionType sessionType) {
        publishForAllClients(() -> message, sessionType);
    }

    @Override
    public void publishForAllClients(Supplier<String> message, SessionType sessionType) {
        openSessions(sessionType).forEach(session -> enqueue(session, message));
    }

    private Stream<WebSocketSession> openSessions(SessionType sessionType) {
        return wsSessionManager.getWebSocketSessions().values().stream()
                .filter(Objects::nonNull)
                .filter(WebSocketSession::isOpen)
                .filter(s -> s.getUri() != null)
                .filter(s -> s.getUri().toString().contains(sessionType.getName()));
    }

    private void enqueue(WebSocketSession session, Supplier<String> message) {
        // Kept in the connection's own attributes, so it is discarded together with the connection.
        ((Outbox) session.getAttributes().computeIfAbsent(Outbox.class.getName(), key -> new Outbox(session)))
                .offer(message);
    }

    @Override
    public long liveMapViewerCount() {
        return openSessions(SessionType.SESSION_COUNT)
                .filter(s -> Boolean.TRUE.equals(s.getAttributes().get(WATCHING_LIVE_MAP)))
                .count();
    }

    @Override
    public long sessionsCount(SessionType sessionType) {
        return openSessions(sessionType).count();
    }

    /**
     * One connection's queue. At most one virtual thread writes it at a time, which keeps the order, and
     * only that thread ever waits for the client. A stuck write ends with Tomcat's own send timeout.
     */
    private static final class Outbox implements Runnable {

        private final WebSocketSession session;
        private final ArrayDeque<Supplier<String>> queue = new ArrayDeque<>();
        private boolean writing;
        private boolean losing;

        private Outbox(WebSocketSession session) {
            this.session = session;
        }

        private void offer(Supplier<String> message) {
            if (add(message)) {
                LOG.warn("Client {} is too slow, dropping its oldest messages", session.getId());
            }
        }

        /** Returns true when the client has just started to lose messages. */
        private synchronized boolean add(Supplier<String> message) {
            boolean startedLosing = false;
            if (queue.size() == BACKLOG_LIMIT) {
                queue.poll();
                startedLosing = !losing;
                losing = true;
            }
            queue.add(message);
            if (!writing) {
                writing = true;
                Thread.ofVirtual().name("ws-send-" + session.getId()).start(this);
            }
            return startedLosing;
        }

        private synchronized Supplier<String> next() {
            Supplier<String> message = queue.poll();
            if (message == null) {
                writing = false;
                losing = false;
            }
            return message;
        }

        @Override
        public void run() {
            // shortcut: an Error (e.g. OutOfMemoryError) ends this writer for good and the client gets nothing more,
            // reset `writing` on abnormal exit if the JVM is ever meant to survive one.
            for (Supplier<String> message = next(); message != null; message = next()) {
                if (session.isOpen()) {
                    send(message);
                }
            }
        }

        private void send(Supplier<String> message) {
            try {
                // Evaluated just before the write: the last write must read the latest state.
                String text = message.get();
                session.sendMessage(new TextMessage(text));
                LOG.debug("Message sent to client {}: {}", session.getId(), text);
            } catch (IOException | RuntimeException e) {
                // Expected when a page goes away mid-write (closed tab, lost network); Tomcat then closes the session itself.
                LOG.warn("Error sending message to client {}: {}", session.getId(), e.getMessage());
            }
        }
    }
}
