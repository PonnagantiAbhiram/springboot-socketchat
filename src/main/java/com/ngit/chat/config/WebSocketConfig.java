package com.ngit.chat.config;

import com.ngit.chat.websocket.ChatLinkHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatLinkHandler chatLinkHandler;

    public WebSocketConfig(ChatLinkHandler chatLinkHandler) {
        this.chatLinkHandler = chatLinkHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(chatLinkHandler, "/ws/chat")
                .setAllowedOriginPatterns("*");
    }
}
