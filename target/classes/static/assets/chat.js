(() => {
    const role = document.body.dataset.role;
    if (!role) return;

    const isServer = role === "server";
    const peerLabel = isServer ? "Client" : "Server";

    const els = {
        roomList: document.getElementById("roomList"),
        newRoomInput: document.getElementById("newRoomInput"),
        addRoomBtn: document.getElementById("addRoomBtn"),
        endpointLabel: document.getElementById("endpointLabel"),
        peerAvatar: document.getElementById("peerAvatar"),
        peerTitle: document.getElementById("peerTitle"),
        peerStatus: document.getElementById("peerStatus"),
        latencyChip: document.getElementById("latencyChip"),
        toggleBtn: document.getElementById("toggleLinkBtn"),
        exportBtn: document.getElementById("exportBtn"),
        byeBtn: document.getElementById("byeBtn"),
        clearBtn: document.getElementById("clearBtn"),
        messages: document.getElementById("messages"),
        emptyHint: document.getElementById("emptyHint"),
        form: document.getElementById("chatForm"),
        input: document.getElementById("messageInput"),
        sendBtn: document.getElementById("sendBtn"),
        emojiToggleBtn: document.getElementById("emojiToggleBtn"),
        emojiTray: document.getElementById("emojiTray"),
        settingsBtn: document.getElementById("settingsBtn"),
        settingsModal: document.getElementById("settingsModal"),
        hostInput: document.getElementById("hostInput"),
        portInput: document.getElementById("portInput"),
        protoSelect: document.getElementById("protoSelect"),
        saveEndpointBtn: document.getElementById("saveEndpointBtn"),
        resetEndpointBtn: document.getElementById("resetEndpointBtn"),
        closeModalBtn: document.getElementById("closeModalBtn")
    };

    const STORAGE_KEY = "wa_socket_endpoint";
    let currentRoom = new URLSearchParams(window.location.search).get("room") || "general";
    let ws = null;
    let manualClose = false;
    let reconnectTimer = null;
    let pingTimer = null;
    let typingStopTimer = null;
    let isTyping = false;
    let currentStatus = null;
    let peerTyping = false;
    let transcript = [];

    function getSavedEndpoint() {
        try {
            const raw = localStorage.getItem(STORAGE_KEY);
            return raw ? JSON.parse(raw) : null;
        } catch {
            return null;
        }
    }

    function resolveBaseHttpUrl() {
        const saved = getSavedEndpoint();
        if (saved && saved.host) {
            const httpProto = saved.proto === "wss" ? "https" : "http";
            const portPart = saved.port ? `:${saved.port}` : "";
            return `${httpProto}://${saved.host}${portPart}`;
        }
        return window.location.origin;
    }

    function resolveWsUrl() {
        const saved = getSavedEndpoint();
        if (saved && saved.host) {
            const portPart = saved.port ? `:${saved.port}` : "";
            els.endpointLabel.textContent = `${saved.host}${portPart}`;
            return `${saved.proto}://${saved.host}${portPart}/ws/chat?role=${role}&room=${encodeURIComponent(currentRoom)}`;
        }
        const proto = window.location.protocol === "https:" ? "wss" : "ws";
        els.endpointLabel.textContent = window.location.host;
        return `${proto}://${window.location.host}/ws/chat?role=${role}&room=${encodeURIComponent(currentRoom)}`;
    }

    function connectWebSocket() {
        if (reconnectTimer) {
            clearTimeout(reconnectTimer);
            reconnectTimer = null;
        }
        if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
            manualClose = true;
            ws.close();
        }
        manualClose = false;
        setPeerStatus("connecting...", "waiting");
        ws = new WebSocket(resolveWsUrl());

        ws.addEventListener("open", () => {
            startHeartbeat();
            refreshRooms();
        });

        ws.addEventListener("message", (event) => {
            let data;
            try {
                data = JSON.parse(event.data);
            } catch {
                return;
            }
            handleEvent(data);
        });

        ws.addEventListener("close", () => {
            stopHeartbeat();
            if (!manualClose) {
                setPeerStatus("reconnecting...", "offline");
                els.latencyChip.textContent = "-- ms";
                els.input.disabled = true;
                els.sendBtn.disabled = true;
                els.byeBtn.disabled = true;
                reconnectTimer = setTimeout(connectWebSocket, 2000);
            }
        });
    }

    function startHeartbeat() {
        stopHeartbeat();
        sendPing();
        pingTimer = setInterval(sendPing, 5000);
    }

    function stopHeartbeat() {
        if (pingTimer) {
            clearInterval(pingTimer);
            pingTimer = null;
        }
    }

    function sendPing() {
        sendJson({ type: "ping", clientTs: Date.now() });
    }

    function sendJson(payload) {
        if (ws && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify(payload));
            return true;
        }
        return false;
    }

    function handleEvent(data) {
        switch (data.type) {
            case "status":
                updateStatusUI(data);
                refreshRooms();
                break;
            case "history":
                clearMessagesDOM();
                transcript = [];
                (data.messages || []).forEach(appendChatMessage);
                break;
            case "chat":
                appendChatMessage(data);
                refreshRooms();
                break;
            case "system":
                appendSystemMessage(data.text, data.timestamp);
                break;
            case "typing":
                if (data.sender && data.sender.toLowerCase() !== role) {
                    peerTyping = Boolean(data.active);
                    renderPeerSubtitle();
                }
                break;
            case "pong":
                if (typeof data.clientTs === "number") {
                    const rtt = Math.max(1, Date.now() - data.clientTs);
                    els.latencyChip.textContent = `${rtt} ms`;
                }
                break;
        }
    }

    function updateStatusUI(status) {
        currentStatus = status;
        els.peerTitle.textContent = `${peerLabel} • #${status.room || currentRoom}`;
        els.peerAvatar.textContent = isServer ? "C" : "S";

        const connected = status.linkState === "CONNECTED";
        renderPeerSubtitle();

        const ownActive = isServer ? status.serverActive : status.clientActive;
        if (isServer) {
            els.toggleBtn.textContent = ownActive ? "Pause Server" : "Start Server";
        } else {
            els.toggleBtn.textContent = ownActive ? "Disconnect" : "Connect";
        }
        els.toggleBtn.className = ownActive ? "wa-btn" : "wa-btn wa-btn-green";

        els.input.disabled = !connected;
        els.sendBtn.disabled = !connected;
        els.byeBtn.disabled = !connected;
        els.input.placeholder = connected
            ? `Type a message to ${peerLabel} (#${currentRoom})...`
            : `Waiting for connection in #${currentRoom}...`;

        if (!connected) {
            peerTyping = false;
        }
    }

    function renderPeerSubtitle() {
        if (!currentStatus) return;
        if (peerTyping && currentStatus.linkState === "CONNECTED") {
            setPeerStatus("typing...", "online");
            return;
        }
        switch (currentStatus.linkState) {
            case "CONNECTED":
                setPeerStatus("online • connected", "online");
                break;
            case "LISTENING":
                setPeerStatus(isServer ? "waiting for client..." : "server online • click Connect", "waiting");
                break;
            case "WAITING_FOR_SERVER":
                setPeerStatus(isServer ? "server paused • client waiting" : "waiting for server...", "waiting");
                break;
            case "CLOSED_BYE":
                setPeerStatus("chat ended ('bye')", "closed");
                break;
            default:
                setPeerStatus("offline", "offline");
        }
    }

    function setPeerStatus(text, cssClass) {
        els.peerStatus.className = `wa-peer-status ${cssClass}`;
        els.peerStatus.innerHTML = `<span class="status-dot"></span><span>${text}</span>`;
    }

    function clearMessagesDOM() {
        els.messages.innerHTML = "";
        if (els.emptyHint) {
            els.emptyHint.style.display = "block";
            els.messages.appendChild(els.emptyHint);
        }
    }

    function appendChatMessage(msg) {
        if (els.emptyHint) els.emptyHint.style.display = "none";
        transcript.push(msg);

        const isOutgoing = msg.sender && msg.sender.toLowerCase() === role;
        const row = document.createElement("div");
        row.className = `wa-msg-row ${isOutgoing ? "outgoing" : "incoming"}`;

        const bubble = document.createElement("div");
        bubble.className = "wa-bubble";

        if (!isOutgoing) {
            const sender = document.createElement("div");
            sender.className = "wa-bubble-sender";
            sender.textContent = msg.sender === "SERVER" ? "Server" : "Client";
            bubble.appendChild(sender);
        }

        const body = document.createElement("span");
        body.textContent = msg.text;
        bubble.appendChild(body);

        const meta = document.createElement("span");
        meta.className = "wa-bubble-meta";
        meta.textContent = formatTime(msg.timestamp);
        if (isOutgoing) {
            const ticks = document.createElement("span");
            ticks.className = "wa-ticks";
            ticks.textContent = "✓✓";
            meta.appendChild(ticks);
        }
        bubble.appendChild(meta);

        row.appendChild(bubble);
        els.messages.appendChild(row);
        els.messages.scrollTop = els.messages.scrollHeight;
    }

    function appendSystemMessage(text, ts) {
        if (els.emptyHint) els.emptyHint.style.display = "none";
        const pill = document.createElement("div");
        pill.className = "wa-system-pill";
        pill.textContent = `${formatTime(ts)} • ${text}`;
        els.messages.appendChild(pill);
        els.messages.scrollTop = els.messages.scrollHeight;
    }

    function formatTime(iso) {
        const d = iso ? new Date(iso) : new Date();
        return d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
    }

    async function refreshRooms() {
        try {
            const res = await fetch(`${resolveBaseHttpUrl()}/api/rooms`);
            if (!res.ok) return;
            const rooms = await res.json();
            renderRoomList(rooms);
        } catch {
            // Ignore transient fetch errors when switching endpoints
        }
    }

    function renderRoomList(rooms) {
        els.roomList.innerHTML = "";
        rooms.forEach((r) => {
            const item = document.createElement("div");
            item.className = "wa-room-item" + (r.room === currentRoom ? " active" : "");
            item.addEventListener("click", () => switchRoom(r.room));

            const avatar = document.createElement("div");
            avatar.className = "wa-avatar wa-avatar-room";
            avatar.textContent = "#";

            const info = document.createElement("div");
            info.className = "wa-room-info";

            const top = document.createElement("div");
            top.className = "wa-room-top";

            const name = document.createElement("div");
            name.className = "wa-room-name";
            name.textContent = `#${r.room}`;

            const pill = document.createElement("span");
            pill.className = "wa-room-pill " + roomPillClass(r.linkState);
            pill.textContent = roomPillText(r.linkState);

            top.appendChild(name);
            top.appendChild(pill);

            const preview = document.createElement("div");
            preview.className = "wa-room-preview";
            preview.textContent = r.lastMessage || r.reason || "No messages yet";

            info.appendChild(top);
            info.appendChild(preview);
            item.appendChild(avatar);
            item.appendChild(info);
            els.roomList.appendChild(item);
        });
    }

    function roomPillClass(state) {
        if (state === "CONNECTED") return "pill-connected";
        if (state === "LISTENING" || state === "WAITING_FOR_SERVER") return "pill-waiting";
        if (state === "CLOSED_BYE") return "pill-closed";
        return "pill-offline";
    }

    function roomPillText(state) {
        if (state === "CONNECTED") return "Online";
        if (state === "LISTENING" || state === "WAITING_FOR_SERVER") return "Waiting";
        if (state === "CLOSED_BYE") return "Ended";
        return "Offline";
    }

    function switchRoom(roomName) {
        const clean = roomName.trim().toLowerCase().replace(/[^a-z0-9_-]/g, "-");
        if (!clean || clean === currentRoom) return;
        currentRoom = clean;
        const url = new URL(window.location.href);
        url.searchParams.set("room", clean);
        window.history.replaceState({}, "", url);
        clearMessagesDOM();
        transcript = [];
        peerTyping = false;
        connectWebSocket();
    }

    function emitTyping(active) {
        if (isTyping === active) return;
        isTyping = active;
        sendJson({ type: "typing", active });
    }

    function exportTranscript() {
        const lines = transcript.map((m) => {
            const t = m.timestamp ? new Date(m.timestamp).toLocaleString() : "";
            return `[${t}] ${m.sender}: ${m.text}`;
        });
        const content = lines.length ? lines.join("\n") : `No messages in #${currentRoom} yet.`;
        const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
        const a = document.createElement("a");
        a.href = URL.createObjectURL(blob);
        a.download = `chat-${currentRoom}-${role}.txt`;
        a.click();
        URL.revokeObjectURL(a.href);
    }

    // Event bindings
    els.form.addEventListener("submit", (e) => {
        e.preventDefault();
        const text = els.input.value.trim();
        if (!text) return;
        if (sendJson({ type: "chat", text })) {
            els.input.value = "";
            emitTyping(false);
        }
    });

    els.input.addEventListener("input", () => {
        if (!currentStatus || currentStatus.linkState !== "CONNECTED") return;
        emitTyping(els.input.value.trim().length > 0);
        clearTimeout(typingStopTimer);
        typingStopTimer = setTimeout(() => emitTyping(false), 1200);
    });

    els.toggleBtn.addEventListener("click", () => {
        const ownActive = currentStatus && (isServer ? currentStatus.serverActive : currentStatus.clientActive);
        sendJson({ type: "control", action: ownActive ? "stop" : "start" });
    });

    els.byeBtn.addEventListener("click", () => sendJson({ type: "chat", text: "bye" }));
    els.exportBtn.addEventListener("click", exportTranscript);

    els.clearBtn.addEventListener("click", () => {
        clearMessagesDOM();
        transcript = [];
        sendJson({ type: "control", action: "reset" });
    });

    els.addRoomBtn.addEventListener("click", () => {
        if (els.newRoomInput.value.trim()) {
            switchRoom(els.newRoomInput.value);
            els.newRoomInput.value = "";
        }
    });

    els.newRoomInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            els.addRoomBtn.click();
        }
    });

    els.emojiToggleBtn.addEventListener("click", () => {
        els.emojiTray.classList.toggle("open");
    });

    els.emojiTray.querySelectorAll("button").forEach((btn) => {
        btn.addEventListener("click", () => {
            if (!els.input.disabled) {
                els.input.value += btn.textContent;
                els.input.focus();
            }
            els.emojiTray.classList.remove("open");
        });
    });

    // Host/Port modal
    els.settingsBtn.addEventListener("click", () => {
        const saved = getSavedEndpoint();
        els.hostInput.value = saved?.host || window.location.hostname;
        els.portInput.value = saved?.port || window.location.port || "";
        els.protoSelect.value = saved?.proto || (window.location.protocol === "https:" ? "wss" : "ws");
        els.settingsModal.classList.add("open");
    });

    els.closeModalBtn.addEventListener("click", () => els.settingsModal.classList.remove("open"));

    els.saveEndpointBtn.addEventListener("click", () => {
        const host = els.hostInput.value.trim();
        const port = els.portInput.value.trim();
        const proto = els.protoSelect.value;
        if (host) {
            localStorage.setItem(STORAGE_KEY, JSON.stringify({ host, port, proto }));
        }
        els.settingsModal.classList.remove("open");
        connectWebSocket();
    });

    els.resetEndpointBtn.addEventListener("click", () => {
        localStorage.removeItem(STORAGE_KEY);
        els.settingsModal.classList.remove("open");
        connectWebSocket();
    });

    connectWebSocket();
    setInterval(refreshRooms, 3000);
})();
