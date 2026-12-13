package com.freeswitch.integration.event;

/**
 * Types of call events from FreeSWITCH
 */
public enum CallEventType {
    CHANNEL_CREATE("Channel Created"),
    OUTGOING("Outgoing Call Initiated"),
    RINGING("Target Ringing"),
    PROGRESS("Call Progress"),
    PROGRESS_MEDIA("Early Media"),
    ANSWERED("Call Answered/Connected"),
    BRIDGED("Call Bridged"),
    UNBRIDGED("Call Unbridged"),
    HANGUP("Call Hung Up"),
    CONFERENCE("Conference Event"),
    CUSTOM("Custom Event"),
    OTHER("Other Event");

    private final String description;

    CallEventType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}