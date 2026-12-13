package com.freeswitch.integration.service;

import com.freeswitch.integration.esl.EslClient;
import com.freeswitch.integration.event.CallEvent;
import com.freeswitch.integration.event.CallEventType;
import org.junit.jupiter.api.Test;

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
}