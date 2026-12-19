package com.ngit.chat.websocket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages per-room dual-endpoint WebSocket communication links between
 * Server UI and Client UI windows, including in-memory message history.
 */
@Component
public class ChatLinkHandler extends TextWebSocketHandler {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final int MAX_HISTORY = 200;
    private static final List<String> DEFAULT_ROOMS = List.of("general", "room-1", "room-2");

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, RoomState> rooms = new ConcurrentHashMap<>();

    public ChatLinkHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        for (String room : DEFAULT_ROOMS) {
            rooms.put(room, new RoomState(room));
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String role = extractQueryParam(session.getUri(), "role", "").toLowerCase();
        if (!"server".equals(role) && !"client".equals(role)) {
            session.close(CloseStatus.BAD_DATA.withReason("Invalid role. Use ?role=server or ?role=client"));
            return;
        }

        String roomId = sanitizeRoom(extractQueryParam(session.getUri(), "room", "general"));
        RoomState room = rooms.computeIfAbsent(roomId, RoomState::new);

        WebSocketSession superseded = null;
        List<Map<String, Object>> historySnapshot;
        synchronized (room.lock) {
            session.getAttributes().put("role", role);
            session.getAttributes().put("room", roomId);
            if ("server".equals(role)) {
                if (room.serverSession != null && room.serverSession.isOpen()
                        && !room.serverSession.getId().equals(session.getId())) {
                    superseded = room.serverSession;
                }
                room.serverSession = session;
                room.serverActive = true;
                room.closedByBye = false;
                room.lastReason = room.clientActive
                        ? "Both endpoints online"
                        : "Server online, waiting for client";
            } else {
                if (room.clientSession != null && room.clientSession.isOpen()
                        && !room.clientSession.getId().equals(session.getId())) {
                    superseded = room.clientSession;
                }
                room.clientSession = session;
                room.clientActive = true;
                room.closedByBye = false;
                room.lastReason = room.serverActive
                        ? "Both endpoints online"
                        : "Client ready, waiting for server";
            }
            historySnapshot = new ArrayList<>(room.history);
        }

        if (superseded != null) {
            sendSafely(superseded, Map.of(
                    "type", "system",
                    "room", roomId,
                    "text", "Session moved to a newer " + role + " tab.",
                    "timestamp", nowIso()
            ));
            try {
                superseded.close(CloseStatus.NORMAL.withReason("Superseded by newer tab"));
            } catch (IOException ignored) {
            }
        }

        // Replay recent room history to the newly connected tab
        if (!historySnapshot.isEmpty()) {
            sendSafely(session, Map.of(
                    "type", "history",
                    "room", roomId,
                    "messages", historySnapshot
            ));
        }

        broadcastSystem(room, "server".equals(role)
                ? "Server joined #" + roomId + "."
                : "Client joined #" + roomId + ".");
        broadcastStatus(room);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String role = (String) session.getAttributes().get("role");
        String roomId = (String) session.getAttributes().get("room");
        if (role == null || roomId == null) {
            return;
        }
        RoomState room = rooms.get(roomId);
        if (room == null) {
            return;
        }

        Map<String, Object> payload;
        try {
            payload = objectMapper.readValue(message.getPayload(), MAP_TYPE);
        } catch (Exception ex) {
            sendSafely(session, Map.of(
                    "type", "system",
                    "room", roomId,
                    "text", "Malformed message payload.",
                    "timestamp", nowIso()
            ));
            return;
        }

        String type = String.valueOf(payload.getOrDefault("type", ""));
        switch (type) {
            case "ping" -> handlePing(session, payload);
            case "typing" -> handleTyping(room, role, payload);
            case "control" -> handleControl(room, role, payload);
            case "chat" -> handleChat(session, room, role, payload);
            default -> sendSafely(session, Map.of(
                    "type", "system",
                    "room", roomId,
                    "text", "Unsupported event type: " + type,
                    "timestamp", nowIso()
            ));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String role = (String) session.getAttributes().get("role");
        String roomId = (String) session.getAttributes().get("room");
        if (role == null || roomId == null) {
            return;
        }
        RoomState room = rooms.get(roomId);
        if (room == null) {
            return;
        }

        boolean changed = false;
        synchronized (room.lock) {
            if ("server".equals(role) && room.serverSession != null && room.serverSession.getId().equals(session.getId())) {
                room.serverSession = null;
                room.serverActive = false;
                room.lastReason = "Server disconnected";
                changed = true;
            } else if ("client".equals(role) && room.clientSession != null && room.clientSession.getId().equals(session.getId())) {
                room.clientSession = null;
                room.clientActive = false;
                room.lastReason = "Client disconnected";
                changed = true;
            }
        }

        if (changed) {
            broadcastSystem(room, "server".equals(role)
                    ? "Server went offline in #" + roomId + "."
                    : "Client disconnected from #" + roomId + ".");
            broadcastStatus(room);
        }
    }

    public Map<String, Object> getStatusSnapshot(String roomParam) {
        String roomId = sanitizeRoom(roomParam);
        RoomState room = rooms.computeIfAbsent(roomId, RoomState::new);
        synchronized (room.lock) {
            return buildStatusPayloadLocked(room);
        }
    }

    public List<Map<String, Object>> getRoomsOverview() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RoomState room : rooms.values()) {
            synchronized (room.lock) {
                list.add(buildStatusPayloadLocked(room));
            }
        }
        list.sort((a, b) -> String.valueOf(a.get("room")).compareToIgnoreCase(String.valueOf(b.get("room"))));
        return list;
    }

    private void handlePing(WebSocketSession session, Map<String, Object> payload) {
        Map<String, Object> pong = new LinkedHashMap<>();
        pong.put("type", "pong");
        pong.put("clientTs", payload.get("clientTs"));
        pong.put("serverTs", System.currentTimeMillis());
        sendSafely(session, pong);
    }

    private void handleTyping(RoomState room, String role, Map<String, Object> payload) {
        boolean active = Boolean.TRUE.equals(payload.get("active"));
        WebSocketSession target;
        synchronized (room.lock) {
            if (!isLinkConnectedLocked(room)) {
                return;
            }
            target = "server".equals(role) ? room.clientSession : room.serverSession;
        }
        sendSafely(target, Map.of(
                "type", "typing",
                "room", room.id,
                "sender", role.toUpperCase(),
                "active", active
        ));
    }

    private void handleControl(RoomState room, String role, Map<String, Object> payload) {
        String action = String.valueOf(payload.getOrDefault("action", "")).toLowerCase();
        String notice = null;

        synchronized (room.lock) {
            switch (action) {
                case "start" -> {
                    room.closedByBye = false;
                    if ("server".equals(role)) {
                        room.serverActive = true;
                        room.lastReason = room.clientActive
                                ? "Link connected"
                                : "Server online, waiting for client";
                        notice = "Server started listening in #" + room.id + ".";
                    } else {
                        room.clientActive = true;
                        room.lastReason = room.serverActive
                                ? "Link connected"
                                : "Client waiting for server";
                        notice = "Client connected to #" + room.id + ".";
                    }
                }
                case "stop" -> {
                    if ("server".equals(role)) {
                        room.serverActive = false;
                        room.lastReason = "Server paused";
                        notice = "Server paused link in #" + room.id + ".";
                    } else {
                        room.clientActive = false;
                        room.lastReason = "Client disconnected";
                        notice = "Client disconnected from #" + room.id + ".";
                    }
                }
                case "reset" -> {
                    room.messageCount.set(0);
                    room.history.clear();
                    room.closedByBye = false;
                    room.lastReason = "Chat history cleared";
                    notice = "Chat history cleared.";
                }
                default -> {
                    return;
                }
            }
        }

        if (notice != null) {
            broadcastSystem(room, notice);
        }
        broadcastStatus(room);
    }

    private void handleChat(WebSocketSession senderSession, RoomState room, String role, Map<String, Object> payload) {
        String rawText = payload.get("text") == null ? "" : String.valueOf(payload.get("text"));
        String text = rawText.trim();
        if (text.isEmpty()) {
            return;
        }

        WebSocketSession serverTarget;
        WebSocketSession clientTarget;
        boolean bye = "bye".equalsIgnoreCase(text);

        Map<String, Object> chatEvent = new LinkedHashMap<>();
        chatEvent.put("type", "chat");
        chatEvent.put("room", room.id);
        chatEvent.put("sender", role.toUpperCase());
        chatEvent.put("text", text);
        chatEvent.put("timestamp", nowIso());
        chatEvent.put("isBye", bye);

        synchronized (room.lock) {
            if (!isLinkConnectedLocked(room)) {
                sendSafely(senderSession, Map.of(
                        "type", "system",
                        "room", room.id,
                        "text", "Cannot send message: communication link is not connected yet.",
                        "timestamp", nowIso()
                ));
                return;
            }
            serverTarget = room.serverSession;
            clientTarget = room.clientSession;
            room.messageCount.incrementAndGet();
            if (room.history.size() >= MAX_HISTORY) {
                room.history.remove(0);
            }
            room.history.add(chatEvent);

            if (bye) {
                room.clientActive = false;
                room.serverActive = false;
                room.closedByBye = true;
                room.lastReason = "Chat ended via 'bye' from " + role;
            }
        }

        sendSafely(serverTarget, chatEvent);
        sendSafely(clientTarget, chatEvent);

        sendSafely("server".equals(role) ? clientTarget : serverTarget, Map.of(
                "type", "typing",
                "room", room.id,
                "sender", role.toUpperCase(),
                "active", false
        ));

        if (bye) {
            broadcastSystem(room, role.toUpperCase() + " sent \"bye\" — link closed.");
        }
        broadcastStatus(room);
    }

    private boolean isLinkConnectedLocked(RoomState room) {
        return room.serverSession != null && room.serverSession.isOpen() && room.serverActive
                && room.clientSession != null && room.clientSession.isOpen() && room.clientActive;
    }

    private Map<String, Object> buildStatusPayloadLocked(RoomState room) {
        boolean serverOnline = room.serverSession != null && room.serverSession.isOpen();
        boolean clientOnline = room.clientSession != null && room.clientSession.isOpen();
        boolean sActive = serverOnline && room.serverActive;
        boolean cActive = clientOnline && room.clientActive;

        String linkState;
        if (sActive && cActive) {
            linkState = "CONNECTED";
        } else if (room.closedByBye) {
            linkState = "CLOSED_BYE";
        } else if (sActive) {
            linkState = "LISTENING";
        } else if (cActive) {
            linkState = "WAITING_FOR_SERVER";
        } else {
            linkState = "OFFLINE";
        }

        String lastMessagePreview = "";
        if (!room.history.isEmpty()) {
            Map<String, Object> last = room.history.get(room.history.size() - 1);
            lastMessagePreview = last.get("sender") + ": " + last.get("text");
        }

        Map<String, Object> status = new LinkedHashMap<>();
        status.put("type", "status");
        status.put("room", room.id);
        status.put("linkState", linkState);
        status.put("serverOnline", serverOnline);
        status.put("serverActive", sActive);
        status.put("clientOnline", clientOnline);
        status.put("clientActive", cActive);
        status.put("messageCount", room.messageCount.get());
        status.put("lastMessage", lastMessagePreview);
        status.put("reason", room.lastReason);
        status.put("timestamp", nowIso());
        return status;
    }

    private void broadcastStatus(RoomState room) {
        WebSocketSession s;
        WebSocketSession c;
        Map<String, Object> status;
        synchronized (room.lock) {
            s = room.serverSession;
            c = room.clientSession;
            status = buildStatusPayloadLocked(room);
        }
        sendSafely(s, status);
        sendSafely(c, status);
    }

    private void broadcastSystem(RoomState room, String text) {
        WebSocketSession s;
        WebSocketSession c;
        synchronized (room.lock) {
            s = room.serverSession;
            c = room.clientSession;
        }
        Map<String, Object> event = Map.of(
                "type", "system",
                "room", room.id,
                "text", text,
                "timestamp", nowIso()
        );
        sendSafely(s, event);
        sendSafely(c, event);
    }

    private void sendSafely(WebSocketSession session, Map<String, Object> payload) {
        if (session == null || !session.isOpen()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException | IllegalStateException ignored) {
        }
    }

    private String sanitizeRoom(String raw) {
        if (raw == null || raw.isBlank()) {
            return "general";
        }
        String cleaned = raw.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "-");
        return cleaned.isEmpty() ? "general" : cleaned;
    }

    private String extractQueryParam(URI uri, String key, String fallback) {
        if (uri == null || uri.getQuery() == null) {
            return fallback;
        }
        for (String param : uri.getQuery().split("&")) {
            String[] parts = param.split("=", 2);
            if (parts.length == 2 && key.equals(parts[0])) {
                return parts[1].trim();
            }
        }
        return fallback;
    }

    private String nowIso() {
        return Instant.now().toString();
    }

    private static class RoomState {
        final String id;
        final Object lock = new Object();
        final AtomicInteger messageCount = new AtomicInteger(0);
        final List<Map<String, Object>> history = new ArrayList<>();
        WebSocketSession serverSession;
        WebSocketSession clientSession;
        boolean serverActive;
        boolean clientActive;
        boolean closedByBye;
        String lastReason = "Waiting for endpoints";

        RoomState(String id) {
            this.id = id;
        }
    }
}
