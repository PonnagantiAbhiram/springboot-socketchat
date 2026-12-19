package com.ngit.chat.controller;

import com.ngit.chat.websocket.ChatLinkHandler;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.List;
import java.util.Map;

@Controller
public class PageController {

    private final ChatLinkHandler chatLinkHandler;

    public PageController(ChatLinkHandler chatLinkHandler) {
        this.chatLinkHandler = chatLinkHandler;
    }

    @GetMapping("/client")
    public String clientPage() {
        return "forward:/client.html";
    }

    @GetMapping("/server")
    public String serverPage() {
        return "forward:/server.html";
    }

    @GetMapping("/api/status")
    @ResponseBody
    public Map<String, Object> linkStatus(@RequestParam(defaultValue = "general") String room) {
        return chatLinkHandler.getStatusSnapshot(room);
    }

    @GetMapping("/api/rooms")
    @ResponseBody
    public List<Map<String, Object>> listRooms() {
        return chatLinkHandler.getRoomsOverview();
    }
}
