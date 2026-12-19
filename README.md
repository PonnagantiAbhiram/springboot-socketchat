# Spring Boot Dual-UI Socket Chat (`ChatClient` & `ChatServer` Web Edition)

A ready-to-run & cloud-deployable Spring Boot WebSocket application converting the NGIT Distributed Systems Lab `ChatClient` and `ChatServer` console programs into **two dedicated live web UIs** with real-time **communication link status**.

## Local Links (after starting the app)

- **Control Hub:** `http://localhost:8080/`
- **Client Chat Window:** `http://localhost:8080/client`
- **Server Conversation Window:** `http://localhost:8080/server`
- **Link Status JSON API:** `http://localhost:8080/api/status`
- **Health Check:** `http://localhost:8080/actuator/health`

## Features

- **Dual Dedicated UIs (`/client` & `/server`):** Distinct Client and Server windows with real-time bidirectional messaging.
- **Live Communication Link Status:**
  - `Online • Link Connected` (both Client & Server active)
  - `Online • Waiting for Client` / `Waiting for Server...`
  - `Link Closed ('bye')` (triggered automatically when either side sends `bye`, matching `equalsIgnoreCase("bye")` in the Java lab code)
  - `Link Offline`
- **Live Metrics & Socket Trace:** Transport status, peer status, round-trip latency (ms), message count, typing indicators, and live Java `ServerSocket` / `Socket` lifecycle state trace.

## Run Locally

### Option 1: Using Maven Wrapper (no global Maven required)
```powershell
.\mvnw.cmd spring-boot:run
```

### Option 2: Using Maven
```powershell
mvn spring-boot:run
```

### Option 3: Build & Run Executable JAR
```powershell
.\mvnw.cmd clean package
java -jar target/springboot-socket-chat-1.0.0.jar
```

## Deploy to Render (Recommended — Full Spring Boot + WebSockets)

This project includes a production `Dockerfile` and `render.yaml`:

1. Push the `springboot-socket-chat` folder to a GitHub repository.
2. In [Render](https://render.com), click **New +** -> **Blueprint** (or **Web Service** -> **Docker**).
3. Select your repository (Render auto-detects `render.yaml` and `Dockerfile`).
4. Deploy! Once live at `https://your-app.onrender.com`:
   - Client UI: `https://your-app.onrender.com/client`
   - Server UI: `https://your-app.onrender.com/server`

## Note About Vercel

Vercel is designed for static sites and short-lived serverless functions — it does **not** run persistent Spring Boot JVM processes or stateful WebSocket servers.
- To host everything in one place with WebSockets, deploy this project on **Render**, **Railway**, **Fly.io**, or **Koyeb**.
- If you specifically want to host the static HTML pages (`src/main/resources/static`) on Vercel, deploy this Spring Boot app on Render first, then open the Vercel pages with `?backend=wss://your-app.onrender.com`.
