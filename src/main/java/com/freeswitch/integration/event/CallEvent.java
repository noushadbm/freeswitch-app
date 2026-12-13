package com.freeswitch.integration.event;

import java.time.Instant;

/**
 * Represents a call event from FreeSWITCH
 */
public class CallEvent {
    private final String callUuid;
    private final CallEventType eventType;
    private final String rawEventData;
    private final Instant timestamp;

    public CallEvent(String callUuid, CallEventType eventType, String rawEventData) {
        this.callUuid = callUuid;
        this.eventType = eventType;
        this.rawEventData = rawEventData;
        this.timestamp = Instant.now();
    }

    public String getCallUuid() { return callUuid; }
    public CallEventType getEventType() { return eventType; }
    public String getRawEventData() { return rawEventData; }
    public Instant getTimestamp() { return timestamp; }

    /**
     * Extract a specific header value from the raw event data
     */
    public String getHeader(String headerName) {
        String prefix = headerName + ":";
        for (String line : rawEventData.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    /**
     * Get the hangup cause if this is a hangup event
     */
    public String getHangupCause() {
        return getHeader("Hangup-Cause");
    }

    /**
     * Get the SIP call ID
     */
    public String getSipCallId() {
        return getHeader("SIP-Call-ID");
    }

    /**
     * Get the caller ID number
     */
    public String getCallerIdNumber() {
        return getHeader("Caller-Caller-ID-Number");
    }

    /**
     * Get the destination number
     */
    public String getDestinationNumber() {
        return getHeader("Caller-Destination-Number");
    }

    /**
     * Get the channel state
     */
    public String getChannelState() {
        return getHeader("Channel-State");
    }

    /**
     * Get the answer state
     */
    public String getAnswerState() {
        return getHeader("Answer-State");
    }

    @Override
    public String toString() {
        return "CallEvent{uuid=" + callUuid + ", type=" + eventType + ", timestamp=" + timestamp + "}";
    }
}