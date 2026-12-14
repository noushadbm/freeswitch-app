package com.freeswitch.integration.controller;

import com.freeswitch.integration.esl.EslClient;
import com.freeswitch.integration.service.CallService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * REST Controller for FreeSWITCH call operations
 */
@RestController
@RequestMapping("/api/calls")
public class CallController {

    private static final Logger log = LoggerFactory.getLogger(CallController.class);

    private final CallService callService;
    private final EslClient eslClient;

    @Autowired
    public CallController(CallService callService, EslClient eslClient) {
        this.callService = callService;
        this.eslClient = eslClient;
    }

    @PostMapping("/initiate")
    public CompletableFuture<ResponseEntity<CallService.CallResult>> initiateCall(
            @RequestParam String destination,
            @RequestParam(required = false, defaultValue = "SpringBoot") String callerIdName,
            @RequestParam(required = false, defaultValue = "9999") String callerIdNumber,
            @RequestParam(required = false) String audioFile) {
        
        log.info("API: Initiate call to {}", destination);
        
        if (audioFile != null && !audioFile.isEmpty()) {
            return callService.initiateCall(destination, callerIdName, callerIdNumber, audioFile)
                .thenApply(result -> ResponseEntity.ok(result));
        } else {
            // Use the default audio file by calling the 3-param version which uses defaults
            return callService.initiateCall(destination, callerIdName, callerIdNumber)
                .thenApply(result -> ResponseEntity.ok(result));
        }
    }

    @PostMapping("/{uuid}/audio")
    public CompletableFuture<ResponseEntity<CallService.CallResult>> playAudio(
            @PathVariable String uuid,
            @RequestParam String audioFile) {
        
        log.info("API: Play audio {} to call {}", audioFile, uuid);
        return callService.playAudio(uuid, audioFile)
            .thenApply(result -> ResponseEntity.ok(result));
    }

    @PostMapping("/{uuid}/hangup")
    public CompletableFuture<ResponseEntity<CallService.CallResult>> hangupCall(
            @PathVariable String uuid) {
        
        log.info("API: Hangup call {}", uuid);
        return callService.hangupCall(uuid)
            .thenApply(result -> ResponseEntity.ok(result));
    }

    @GetMapping("/inbound")
    public ResponseEntity<Map<String, CallService.InboundCall>> getInboundCalls() {
        return ResponseEntity.ok(callService.getInboundCalls());
    }

    @GetMapping("/{uuid}")
    public ResponseEntity<CallService.CallState> getCallState(
            @PathVariable String uuid) {
        
        CallService.CallState state = callService.getCallState(uuid);
        if (state == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(state);
    }

    @GetMapping
    public ResponseEntity<Map<String, CallService.CallState>> getAllCalls() {
        return ResponseEntity.ok(callService.getAllActiveCalls());
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        return ResponseEntity.ok(Map.of(
            "status", "UP",
            "service", "freeswitch-integration",
            "timestamp", System.currentTimeMillis()
        ));
    }

    @GetMapping("/esl/status")
    public ResponseEntity<Map<String, Object>> eslStatus() {
        boolean connected = eslClient.isConnected();
        return ResponseEntity.ok(Map.of(
            "connected", connected,
            "status", connected ? "CONNECTED" : "DISCONNECTED",
            "timestamp", System.currentTimeMillis()
        ));
    }
}