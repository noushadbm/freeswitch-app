package com.freeswitch.integration.service;

import com.freeswitch.integration.config.FreeswitchProperties;
import com.freeswitch.integration.esl.EslClient;
import com.freeswitch.integration.event.CallEvent;
import com.freeswitch.integration.event.CallEventType;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Simple tests for CallService - tests the data classes and enums
 */
class CallServiceTest {

    @Test
    void testCallStatusEnum() {
        assertEquals("Call Initiated", CallService.CallStatus.INITIATED.getDescription());
        assertEquals("Ringing", CallService.CallStatus.RINGING.getDescription());
        assertEquals("Connected", CallService.CallStatus.CONNECTED.getDescription());
        assertEquals("Playing Audio", CallService.CallStatus.AUDIO_PLAYING.getDescription());
        assertEquals("Hanging Up", CallService.CallStatus.HANGING_UP.getDescription());
        assertEquals("Completed", CallService.CallStatus.COMPLETED.getDescription());
        assertEquals("Failed", CallService.CallStatus.FAILED.getDescription());
        assertEquals("Not Found", CallService.CallStatus.NOT_FOUND.getDescription());
    }

    @Test
    void testCallEventTypeEnum() {
        assertEquals("Channel Created", CallEventType.CHANNEL_CREATE.getDescription());
        assertEquals("Outgoing Call Initiated", CallEventType.OUTGOING.getDescription());
        assertEquals("Target Ringing", CallEventType.RINGING.getDescription());
        assertEquals("Call Progress", CallEventType.PROGRESS.getDescription());
        assertEquals("Early Media", CallEventType.PROGRESS_MEDIA.getDescription());
        assertEquals("Call Answered/Connected", CallEventType.ANSWERED.getDescription());
        assertEquals("Call Bridged", CallEventType.BRIDGED.getDescription());
        assertEquals("Call Unbridged", CallEventType.UNBRIDGED.getDescription());
        assertEquals("Call Hung Up", CallEventType.HANGUP.getDescription());
        assertEquals("Conference Event", CallEventType.CONFERENCE.getDescription());
        assertEquals("Custom Event", CallEventType.CUSTOM.getDescription());
        assertEquals("Other Event", CallEventType.OTHER.getDescription());
    }

    @Test
    void testCallResult() {
        CallService.CallResult result = new CallService.CallResult("test-uuid", CallService.CallStatus.INITIATED, "Test message");
        assertEquals("test-uuid", result.getCallUuid());
        assertEquals(CallService.CallStatus.INITIATED, result.getStatus());
        assertEquals("Test message", result.getMessage());
    }

    @Test
    void testCallState() {
        CallService.CallState state = new CallService.CallState("1001", "TestApp", "9999", "test.wav");
        assertEquals("1001", state.getDestinationNumber());
        assertEquals("TestApp", state.getCallerIdName());
        assertEquals("9999", state.getCallerIdNumber());
        assertEquals("test.wav", state.getAudioFile());
        assertEquals(CallService.CallStatus.INITIATED, state.getStatus());
        assertFalse(state.isAudioPlayed());
        assertFalse(state.isAudioPlaying());
        
        state.setCallUuid("test-uuid");
        assertEquals("test-uuid", state.getCallUuid());
        
        state.setStatus(CallService.CallStatus.RINGING);
        assertEquals(CallService.CallStatus.RINGING, state.getStatus());
        
        state.setAudioPlayed(true);
        assertTrue(state.isAudioPlayed());
    }

    @Test
    void testCallStateDuration() throws InterruptedException {
        CallService.CallState state = new CallService.CallState("1001", "TestApp", "9999", "test.wav");
        long start = state.getStartTime();
        Thread.sleep(10);
        long duration = state.getDuration();
        assertTrue(duration >= 10);
    }

    @Test
    void testInboundCallRegisteredAndAudioPlayedOnAnswer() {
        StubEslClient eslClient = new StubEslClient();
        CallService callService = newInboundCallService(eslClient);

        invokeEventHandler(callService,
                inboundEvent("call-1", CallEventType.CHANNEL_CREATE, "CHANNEL_CREATE", "1001", "5000"));
        assertEquals(1, callService.getInboundCalls().size());
        assertTrue(eslClient.answered.contains("call-1"),
                "inbound call should be auto-answered");

        invokeEventHandler(callService,
                inboundEvent("call-1", CallEventType.ANSWERED, "CHANNEL_ANSWER", "1001", "5000"));

        assertTrue(eslClient.played.contains("call-1|/sounds/welcome.wav"),
                "default audio should be played on answer");

        invokeEventHandler(callService,
                inboundEvent("call-1", CallEventType.HANGUP, "CHANNEL_HANGUP", "1001", "5000"));
        assertTrue(callService.getInboundCalls().isEmpty());
    }

    @Test
    void testInboundCallToOtherExtensionIsIgnored() {
        StubEslClient eslClient = new StubEslClient();
        CallService callService = newInboundCallService(eslClient);

        invokeEventHandler(callService,
                inboundEvent("call-2", CallEventType.CHANNEL_CREATE, "CHANNEL_CREATE", "1001", "1002"));
        invokeEventHandler(callService,
                inboundEvent("call-2", CallEventType.ANSWERED, "CHANNEL_ANSWER", "1001", "1002"));

        assertTrue(callService.getInboundCalls().isEmpty());
        assertTrue(eslClient.played.isEmpty());
    }

    private static CallService newInboundCallService(EslClient eslClient) {
        FreeswitchProperties properties = new FreeswitchProperties();
        properties.getInbound().setExtension("5000");
        properties.getInbound().setAutoAnswer(true);
        properties.getInbound().setAudioFile("");
        return new CallService(eslClient, properties,
                "/sounds/welcome.wav", "SpringBoot", "9999");
    }

    private static void invokeEventHandler(CallService callService, CallEvent event) {
        ReflectionTestUtils.invokeMethod(callService, "handleCallEvent", event);
    }

    private static CallEvent inboundEvent(String uuid, CallEventType eventType,
                                          String eventName, String caller, String destination) {
        String raw = "Event-Name: " + eventName + "\n"
                + "Unique-ID: " + uuid + "\n"
                + "Call-Direction: inbound\n"
                + "Caller-Caller-ID-Number: " + caller + "\n"
                + "Caller-Caller-ID-Name: Zoiper\n"
                + "Caller-Destination-Number: " + destination + "\n"
                + "Channel-Name: sofia/internal/" + caller + "@127.0.0.1:5060\n"
                + "Caller-Context: default\n";
        return new CallEvent(uuid, eventType, raw);
    }

    private static class StubEslClient extends EslClient {
        final List<String> answered = new ArrayList<>();
        final List<String> played = new ArrayList<>();

        StubEslClient() {
            super(new FreeswitchProperties());
        }

        @Override
        public CompletableFuture<Boolean> answerCall(String uuid) {
            answered.add(uuid);
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> playAudio(String uuid, String audioFile) {
            played.add(uuid + "|" + audioFile);
            return CompletableFuture.completedFuture(true);
        }
    }
}