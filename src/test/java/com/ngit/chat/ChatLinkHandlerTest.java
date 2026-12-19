package com.ngit.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatLinkHandlerTest {

    @LocalServerPort
    private int port;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serverAndClientExchangeMessagesAndCloseOnBye() throws Exception {
        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        BlockingQueue<JsonNode> serverEvents = new LinkedBlockingQueue<>();
        BlockingQueue<JsonNode> clientEvents = new LinkedBlockingQueue<>();

        WebSocketSession serverSession = wsClient.execute(
                new QueueHandler(serverEvents, objectMapper),
                new WebSocketHttpHeaders(),
                URI.create("ws://localhost:" + port + "/ws/chat?role=server")
        ).get(5, TimeUnit.SECONDS);

        JsonNode listeningStatus = awaitType(serverEvents, "status", s -> "LISTENING".equals(s.path("linkState").asText()));
        assertThat(listeningStatus.path("serverActive").asBoolean()).isTrue();
        assertThat(listeningStatus.path("clientActive").asBoolean()).isFalse();

        WebSocketSession clientSession = wsClient.execute(
                new QueueHandler(clientEvents, objectMapper),
                new WebSocketHttpHeaders(),
                URI.create("ws://localhost:" + port + "/ws/chat?role=client")
        ).get(5, TimeUnit.SECONDS);

        JsonNode connectedStatus = awaitType(clientEvents, "status", s -> "CONNECTED".equals(s.path("linkState").asText()));
        assertThat(connectedStatus.path("serverActive").asBoolean()).isTrue();
        assertThat(connectedStatus.path("clientActive").asBoolean()).isTrue();

        clientSession.sendMessage(new TextMessage("{\"type\":\"chat\",\"text\":\"Hello Server\"}"));
        JsonNode receivedByServer = awaitType(serverEvents, "chat", c -> "Hello Server".equals(c.path("text").asText()));
        assertThat(receivedByServer.path("sender").asText()).isEqualTo("CLIENT");

        serverSession.sendMessage(new TextMessage("{\"type\":\"chat\",\"text\":\"Hello Client\"}"));
        JsonNode receivedByClient = awaitType(clientEvents, "chat", c -> "Hello Client".equals(c.path("text").asText()));
        assertThat(receivedByClient.path("sender").asText()).isEqualTo("SERVER");

        clientSession.sendMessage(new TextMessage("{\"type\":\"chat\",\"text\":\"bye\"}"));
        JsonNode closedStatus = awaitType(serverEvents, "status", s -> "CLOSED_BYE".equals(s.path("linkState").asText()));
        assertThat(closedStatus.path("serverActive").asBoolean()).isFalse();
        assertThat(closedStatus.path("clientActive").asBoolean()).isFalse();

        clientSession.close();
        serverSession.close();
    }

    private JsonNode awaitType(BlockingQueue<JsonNode> queue, String type, java.util.function.Predicate<JsonNode> matcher)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode node = queue.poll(500, TimeUnit.MILLISECONDS);
            if (node != null && type.equals(node.path("type").asText()) && matcher.test(node)) {
                return node;
            }
        }
        throw new AssertionError("Timed out waiting for event type=" + type);
    }

    private static class QueueHandler extends TextWebSocketHandler {
        private final BlockingQueue<JsonNode> queue;
        private final ObjectMapper mapper;

        QueueHandler(BlockingQueue<JsonNode> queue, ObjectMapper mapper) {
            this.queue = queue;
            this.mapper = mapper;
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
            queue.offer(mapper.readTree(message.getPayload()));
        }
    }
}
