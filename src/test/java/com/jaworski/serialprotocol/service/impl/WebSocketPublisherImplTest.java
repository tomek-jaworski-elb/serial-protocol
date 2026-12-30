package com.jaworski.serialprotocol.service.impl;

import com.jaworski.serialprotocol.configuration.SessionCountWebSockerHandler;
import com.jaworski.serialprotocol.serial.SessionType;
import com.jaworski.serialprotocol.service.WSSessionManager;
import com.jaworski.serialprotocol.service.WebSocketPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Slow and failing clients: no publishing or scheduler thread may wait for any of them. */
// Separate thread: a publisher stuck on a lock cannot be interrupted, and the build would hang instead of failing.
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WebSocketPublisherImplTest {

    private static final Duration LIMIT = Duration.ofSeconds(5);

    private final WSSessionManager manager = new WSSessionManager();
    private final WebSocketPublisher publisher = new WebSocketPublisherImpl(manager);
    /** Parks every stalled send or close until the test ends or releases it. */
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void unpark() {
        release.countDown();
    }

    @Test
    void stalledClientsDoNotDelayAHealthyOne() throws Exception {
        IntStream.range(0, 20).forEach(i -> client("stalled-" + i, release));
        Client healthy = client("healthy", null);
        List<String> messages = IntStream.range(0, 200).mapToObj(String::valueOf).toList();

        assertTimeoutPreemptively(LIMIT, () -> messages.forEach(m -> publisher.publishForAllClients(m, SessionType.JSON)));

        assertThat(healthy.receive(messages.size())).containsExactlyElementsOf(messages);
    }

    @Test
    void theBacklogOfAStalledClientIsBoundedAndKeepsTheNewest() throws Exception {
        Client stalled = client("stalled", release);
        publisher.publishForAllClients("first", SessionType.JSON);
        assertThat(stalled.entered.await(LIMIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        IntStream.range(0, 1000).forEach(i -> publisher.publishForAllClients(String.valueOf(i), SessionType.JSON));
        release.countDown();

        List<String> received = stalled.receive(257);
        // Delivery is in order, so nothing can follow the newest message.
        assertThat(received).startsWith("first").endsWith("999");
        assertThat(received.subList(1, 257))
                .containsExactlyElementsOf(IntStream.range(744, 1000).mapToObj(String::valueOf).toList());
        // Only /chart reconnects by itself, so being behind must not cost the connection.
        verify(stalled.session, never()).close();
        verify(stalled.session, never()).close(any(CloseStatus.class));
    }

    @Test
    void theSupplierIsEvaluatedJustBeforeTheWrite() throws Exception {
        Client stalled = client("stalled", release);
        AtomicReference<String> latest = new AtomicReference<>("1");
        publisher.publishForAllClients(latest::get, SessionType.JSON);
        assertThat(stalled.entered.await(LIMIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        publisher.publishForAllClients(latest::get, SessionType.JSON);
        latest.set("2");
        release.countDown();

        assertThat(stalled.receive(2)).containsExactly("1", "2");
    }

    @Test
    void aFailedSendDoesNotStopLaterMessages() throws Exception {
        Client client = client("failing", null);
        doAnswer(invocation -> {
            String text = invocation.<TextMessage>getArgument(0).getPayload();
            if (text.equals("io")) {
                throw new IOException("broken pipe");
            }
            if (text.equals("runtime")) {
                throw new IllegalStateException("closed");
            }
            client.received.add(text);
            return null;
        }).when(client.session).sendMessage(any());

        List.of("io", "runtime", "after").forEach(m -> publisher.publishForAllClients(m, SessionType.JSON));

        assertThat(client.receive(1)).containsExactly("after");
    }

    @Test
    void theSilentPageSweepDoesNotWaitForAClose() throws Exception {
        CountDownLatch closing = new CountDownLatch(1);
        WebSocketSession page = client("page", null).session;
        when(page.getUri()).thenReturn(URI.create("ws://localhost" + SessionType.SESSION_COUNT.getName()));
        doAnswer(invocation -> {
            closing.countDown();
            release.await();
            return null;
        }).when(page).close();
        SessionCountWebSockerHandler handler = new SessionCountWebSockerHandler(manager, publisher);
        ReflectionTestUtils.setField(handler, "silenceLimit", Duration.ofSeconds(150));

        assertTimeoutPreemptively(LIMIT, handler::closeSilentPages);

        assertThat(closing.await(LIMIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    }

    /** A registered /json connection; with a gate, every send waits for it. */
    private Client client(String id, CountDownLatch gate) {
        Client client = new Client(mock(WebSocketSession.class), new CountDownLatch(1), new LinkedBlockingQueue<>());
        Map<String, Object> attributes = new ConcurrentHashMap<>();
        when(client.session.getId()).thenReturn(id);
        when(client.session.isOpen()).thenReturn(true);
        when(client.session.getUri()).thenReturn(URI.create("ws://localhost" + SessionType.JSON.getName()));
        when(client.session.getAttributes()).thenReturn(attributes);
        try {
            doAnswer(invocation -> {
                client.entered.countDown();
                if (gate != null) {
                    gate.await();
                }
                client.received.add(invocation.<TextMessage>getArgument(0).getPayload());
                return null;
            }).when(client.session).sendMessage(any());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        manager.getWebSocketSessions().put(id, client.session);
        return client;
    }

    private record Client(WebSocketSession session, CountDownLatch entered, BlockingQueue<String> received) {

        List<String> receive(int count) throws InterruptedException {
            List<String> messages = new ArrayList<>();
            while (messages.size() < count) {
                String message = received.poll(LIMIT.toSeconds(), TimeUnit.SECONDS);
                assertThat(message).as("message %d of %d", messages.size() + 1, count).isNotNull();
                messages.add(message);
            }
            return messages;
        }
    }
}
