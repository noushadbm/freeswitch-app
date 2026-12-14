package com.freeswitch.integration.service;

import com.freeswitch.integration.config.FreeswitchProperties;
import com.freeswitch.integration.esl.EslClient;
import com.freeswitch.integration.event.CallEvent;
import com.freeswitch.integration.event.CallEventType;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Service to manage calls via FreeSWITCH ESL
 */
@Service
public class CallService {

    private static final Logger log = LoggerFactory.getLogger(CallService.class);

    private final EslClient eslClient;
    private final String defaultAudioFile;
    private final String defaultCallerIdName;
    private final String defaultCallerIdNumber;
    private final boolean inboundAutoAnswer;
    private final String inboundAudioFile;
    private final Set<String> inboundExtensions;

    // Track active outbound (API initiated) calls and their states
    private final Map<String, CallState> activeCalls = new ConcurrentHashMap<>();

    // Track calls dialed IN by a softphone (e.g. Zoiper)
    private final Map<String, InboundCall> inboundCalls = new ConcurrentHashMap<>();

    @Autowired
    public CallService(EslClient eslClient,
                       FreeswitchProperties properties,
                       @Value("${freeswitch.audio.default-file:$${sounds_dir}/en/us/callie/welcome.wav}") String defaultAudioFile,
                       @Value("${freeswitch.caller-id.name:SpringBoot}") String defaultCallerIdName,
                       @Value("${freeswitch.caller-id.number:9999}") String defaultCallerIdNumber) {
        this.eslClient = eslClient;
        this.defaultAudioFile = defaultAudioFile;
        this.defaultCallerIdName = defaultCallerIdName;
        this.defaultCallerIdNumber = defaultCallerIdNumber;

        FreeswitchProperties.Inbound inbound = properties.getInbound();
        this.inboundAutoAnswer = inbound.isAutoAnswer();
        this.inboundAudioFile = (inbound.getAudioFile() == null || inbound.getAudioFile().isBlank())
                ? defaultAudioFile
                : inbound.getAudioFile();
        this.inboundExtensions = parseInboundExtensions(inbound.getExtension());
    }

    private static Set<String> parseInboundExtensions(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    @PostConstruct
    public void init() {
        eslClient.setEventHandler(this::handleCallEvent);
        log.info("CallService initialized with event handler");
    }

    /**
     * Initiate a call to an extension with default caller ID
     */
    public CompletableFuture<CallResult> initiateCall(String destinationNumber) {
        return initiateCall(destinationNumber, defaultCallerIdName, defaultCallerIdNumber);
    }

    /**
     * Initiate a call with custom caller ID (uses default audio file)
     */
    public CompletableFuture<CallResult> initiateCall(String destinationNumber, 
                                                       String callerIdName,
                                                       String callerIdNumber) {
        return initiateCall(destinationNumber, callerIdName, callerIdNumber, defaultAudioFile);
    }

    /**
     * Initiate a call with custom parameters
     */
    public CompletableFuture<CallResult> initiateCall(String destinationNumber, 
                                                       String callerIdName,
                                                       String callerIdNumber,
                                                       String audioFile) {
        log.info("Initiating call to {} with caller ID {} <{}>", destinationNumber, callerIdName, callerIdNumber);

        // Generate the channel UUID up-front and register the call BEFORE
        // originating, so no event can arrive for an unknown call.
        String uuid = java.util.UUID.randomUUID().toString();
        CallState callState = new CallState(destinationNumber, callerIdName, callerIdNumber, audioFile);
        callState.setCallUuid(uuid);
        activeCalls.put(uuid, callState);

        return eslClient.originateCall(destinationNumber, callerIdName, callerIdNumber, uuid)
            .thenApply(ignored -> {
                log.info("Call originated with UUID: {}", uuid);
                return new CallResult(uuid, CallStatus.INITIATED, "Call initiated successfully");
            })
            .exceptionally(throwable -> {
                activeCalls.remove(uuid);
                log.error("Failed to initiate call: {}", throwable.getMessage());
                return new CallResult(null, CallStatus.FAILED, "Failed to initiate call: " + throwable.getMessage());
            });
    }

    /**
     * Play audio to an active call
     */
    public CompletableFuture<CallResult> playAudio(String uuid, String audioFile) {
        CallState callState = activeCalls.get(uuid);
        if (callState == null) {
            return CompletableFuture.completedFuture(
                new CallResult(uuid, CallStatus.NOT_FOUND, "Call not found: " + uuid)
            );
        }

        log.info("Playing audio {} to call {}", audioFile, uuid);
        return eslClient.playAudio(uuid, audioFile)
            .thenApply(success -> {
                if (success) {
                    callState.setAudioPlaying(true);
                    return new CallResult(uuid, CallStatus.AUDIO_PLAYING, "Audio playback started");
                } else {
                    return new CallResult(uuid, CallStatus.FAILED, "Failed to start audio playback");
                }
            })
            .exceptionally(throwable -> 
                new CallResult(uuid, CallStatus.FAILED, "Error playing audio: " + throwable.getMessage())
            );
    }

    /**
     * Hangup an active call
     */
    public CompletableFuture<CallResult> hangupCall(String uuid) {
        CallState callState = activeCalls.get(uuid);
        if (callState == null) {
            return CompletableFuture.completedFuture(
                new CallResult(uuid, CallStatus.NOT_FOUND, "Call not found: " + uuid)
            );
        }

        log.info("Hanging up call {}", uuid);
        return eslClient.hangupCall(uuid)
            .thenApply(success -> {
                if (success) {
                    callState.setStatus(CallStatus.HANGING_UP);
                    return new CallResult(uuid, CallStatus.HANGING_UP, "Hangup command sent");
                } else {
                    return new CallResult(uuid, CallStatus.FAILED, "Failed to hangup call");
                }
            })
            .exceptionally(throwable -> 
                new CallResult(uuid, CallStatus.FAILED, "Error hanging up: " + throwable.getMessage())
            );
    }

    /**
     * Get current call state
     */
    public CallState getCallState(String uuid) {
        return activeCalls.get(uuid);
    }

    /**
     * Get all active calls
     */
    public Map<String, CallState> getAllActiveCalls() {
        return new ConcurrentHashMap<>(activeCalls);
    }

    /**
     * Get all calls that were dialed in from a softphone and are still active
     */
    public Map<String, InboundCall> getInboundCalls() {
        return new ConcurrentHashMap<>(inboundCalls);
    }

    /**
     * Handle incoming call events from FreeSWITCH
     */
    private void handleCallEvent(CallEvent event) {
        String uuid = event.getCallUuid();
        CallEventType eventType = event.getEventType();

        // Ignore noise: unmapped/other events (CHANNEL_STATE, PRESENCE_IN, ...)
        if (eventType == null || eventType == CallEventType.OTHER) {
            return;
        }

        String direction = event.getHeader("Call-Direction");
        boolean inbound = "inbound".equalsIgnoreCase(direction);

        // Only log hangup once per tracked call; other legs (B-leg, loopback,
        // etc.) would otherwise produce duplicate HANGUP lines.
        if (eventType == CallEventType.HANGUP
                && !activeCalls.containsKey(uuid)
                && !inboundCalls.containsKey(uuid)) {
            log.debug("Ignoring HANGUP for untracked channel {}", uuid);
            return;
        }

        log.info("=== CALL EVENT ===");
        log.info("UUID: {}", uuid);
        log.info("Event: {} ({})", eventType, eventType.getDescription());
        log.info("Timestamp: {}", event.getTimestamp());
        log.info("Direction: {}", direction != null ? direction : "unknown");
        if (inbound) {
            log.info("Incoming: {} <{}> -> extension {}",
                    event.getHeader("Caller-Caller-ID-Name"),
                    event.getHeader("Caller-Caller-ID-Number"),
                    event.getHeader("Caller-Destination-Number"));
        }

        // Print specific event details
        switch (eventType) {
            case CHANNEL_CREATE:
                log.info("  -> Channel created for call");
                break;
            case OUTGOING:
                log.info("  -> Outgoing call initiated to {}", event.getDestinationNumber());
                break;
            case RINGING:
                log.info("  -> Target is ringing (extension: {})", event.getDestinationNumber());
                break;
            case PROGRESS:
                log.info("  -> Target is ringing / call in progress");
                break;
            case PROGRESS_MEDIA:
                log.info("  -> Early media received");
                break;
            case ANSWERED:
                if (inbound) {
                    log.info("  -> INCOMING CALL ANSWERED");
                } else {
                    log.info("  -> CALL CONNECTED! Target answered");
                    log.info("  -> Caller: {} <{}>", event.getHeader("Caller-Caller-ID-Name"), event.getCallerIdNumber());
                }
                break;
            case BRIDGED:
                log.info("  -> Call bridged with {}", event.getHeader("Bridge-UUID"));
                break;
            case UNBRIDGED:
                log.info("  -> Call unbridged");
                break;
            case HANGUP:
                String cause = event.getHangupCause();
                log.info("  -> CALL HUNG UP. Cause: {}", cause);
                break;
            default:
                log.info("  -> Other event: {}", eventType);
        }

        log.info("==================");

        // Handle calls dialed IN from a softphone (e.g. Zoiper) separately from
        // the API-initiated calls tracked in activeCalls.
        if (inbound) {
            handleInboundCallEvent(event);
        }

        // Update call state
        CallState callState = activeCalls.get(uuid);
        if (callState != null) {
            callState.updateFromEvent(event);
            
            // If call is answered and audio not yet played, play it
            if (eventType == CallEventType.ANSWERED && !callState.isAudioPlayed()) {
                log.info("Call answered, playing audio: {}", callState.getAudioFile());
                playAudio(uuid, callState.getAudioFile())
                    .thenAccept(result -> {
                        if (result.getStatus() == CallService.CallStatus.AUDIO_PLAYING) {
                            callState.setAudioPlayed(true);
                            log.info("Audio playback completed for call {}", uuid);
                        }
                    });
            }
            
            // Remove from active calls on hangup
            if (eventType == CallEventType.HANGUP) {
                activeCalls.remove(uuid);
                log.info("Call {} removed from active calls", uuid);
            }
        }
    }

    /**
     * Track an inbound (softphone -> FreeSWITCH) call and play the configured
     * audio once the call is answered.
     */
    private void handleInboundCallEvent(CallEvent event) {
        String uuid = event.getCallUuid();
        CallEventType eventType = event.getEventType();

        InboundCall call = inboundCalls.get(uuid);
        if (call == null && eventType != CallEventType.HANGUP) {
            // Only handle the extensions configured for the app; other inbound
            // calls (extension to extension) are logged but left alone.
            if (!isInboundTarget(event.getHeader("Caller-Destination-Number"))) {
                log.debug("Ignoring inbound call to {} (not a configured inbound extension)",
                        event.getHeader("Caller-Destination-Number"));
                return;
            }
            call = registerInboundCall(event);
        }
        if (call == null) {
            return;
        }

        switch (eventType) {
            case CHANNEL_CREATE, RINGING, PROGRESS, PROGRESS_MEDIA -> maybeAutoAnswer(call);
            case ANSWERED -> {
                call.setAnswered(true);
                playInboundAudio(call);
            }
            case HANGUP -> {
                inboundCalls.remove(uuid);
                log.info("Incoming call {} ended (cause: {})", uuid, event.getHangupCause());
            }
            default -> {
                // Nothing to do for bridged/unbridged events on the inbound leg.
            }
        }
    }

    private InboundCall registerInboundCall(CallEvent event) {
        String callerName = event.getHeader("Caller-Caller-ID-Name");
        String callerNumber = event.getHeader("Caller-Caller-ID-Number");
        String destination = event.getHeader("Caller-Destination-Number");

        InboundCall call = new InboundCall(
                event.getCallUuid(),
                callerNumber,
                callerName,
                destination,
                inboundAudioFile);
        inboundCalls.put(call.getCallUuid(), call);

        log.info("### INCOMING CALL RECEIVED ###");
        log.info("Caller: {} <{}>", callerName, callerNumber);
        log.info("Dialed extension: {}", destination);
        log.info("Channel: {}", event.getHeader("Channel-Name"));
        log.info("Context: {}", event.getHeader("Caller-Context"));
        log.info("UUID: {}", call.getCallUuid());
        log.info("Auto-answer enabled for this call: {}", shouldAutoAnswer(destination));
        log.info("Audio to play: {}", call.getAudioFile());
        log.info("###############################");
        log.debug("Raw inbound event:\n{}", event.getRawEventData());

        return call;
    }

    /**
     * Answer the inbound call through ESL if it is not answered already. The
     * audio itself is started from the CHANNEL_ANSWER event.
     */
    private void maybeAutoAnswer(InboundCall call) {
        if (!shouldAutoAnswer(call.getDestinationNumber()) || call.isAnswered()) {
            return;
        }
        if (call.answerAttempts() >= 3 || !call.answerInFlight().compareAndSet(false, true)) {
            return;
        }

        log.info("Auto-answering incoming call {} (attempt {})",
                call.getCallUuid(), call.incrementAnswerAttempts());

        eslClient.answerCall(call.getCallUuid())
                .thenAccept(success -> {
                    call.answerInFlight().set(false);
                    if (success) {
                        call.setAnswered(true);
                        log.info("Incoming call {} answered by the application", call.getCallUuid());
                    } else {
                        log.warn("Could not answer incoming call {} yet; will retry on next event",
                                call.getCallUuid());
                    }
                })
                .exceptionally(ex -> {
                    call.answerInFlight().set(false);
                    log.warn("Error answering incoming call {}: {}", call.getCallUuid(), ex.getMessage());
                    return null;
                });
    }

    private void playInboundAudio(InboundCall call) {
        if (!call.audioStarted().compareAndSet(false, true)) {
            return;
        }

        log.info("Incoming call {} answered, playing audio: {}",
                call.getCallUuid(), call.getAudioFile());

        eslClient.playAudio(call.getCallUuid(), call.getAudioFile())
                .thenAccept(success -> {
                    if (success) {
                        log.info("Audio playback started for incoming call {}", call.getCallUuid());
                    } else {
                        log.error("Failed to play audio to incoming call {}", call.getCallUuid());
                    }
                })
                .exceptionally(ex -> {
                    log.error("Error playing audio to incoming call {}: {}",
                            call.getCallUuid(), ex.getMessage());
                    return null;
                });
    }

    private boolean isInboundTarget(String destinationNumber) {
        // No extensions configured -> treat every inbound call as ours.
        if (inboundExtensions.isEmpty()) {
            return true;
        }
        return destinationNumber != null && inboundExtensions.contains(destinationNumber);
    }

    private boolean shouldAutoAnswer(String destinationNumber) {
        return inboundAutoAnswer && isInboundTarget(destinationNumber);
    }

    // Call status enum
    public enum CallStatus {
        INITIATED("Call Initiated"),
        RINGING("Ringing"),
        CONNECTED("Connected"),
        AUDIO_PLAYING("Playing Audio"),
        HANGING_UP("Hanging Up"),
        COMPLETED("Completed"),
        FAILED("Failed"),
        NOT_FOUND("Not Found");

        private final String description;

        CallStatus(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    // Call result class
    public static class CallResult {
        private final String callUuid;
        private final CallStatus status;
        private final String message;

        public CallResult(String callUuid, CallStatus status, String message) {
            this.callUuid = callUuid;
            this.status = status;
            this.message = message;
        }

        public String getCallUuid() { return callUuid; }
        public CallStatus getStatus() { return status; }
        public String getMessage() { return message; }

        @Override
        public String toString() {
            return "CallResult{uuid=" + callUuid + ", status=" + status + ", message='" + message + "'}";
        }
    }

    /**
     * State of a call dialed IN by a softphone (e.g. Zoiper -> extension).
     */
    public static class InboundCall {
        private final String callUuid;
        private final String callerIdNumber;
        private final String callerIdName;
        private final String destinationNumber;
        private final String audioFile;
        private final long startTime = System.currentTimeMillis();
        private final AtomicBoolean answerInFlight = new AtomicBoolean(false);
        private final AtomicInteger answerAttempts = new AtomicInteger(0);
        private final AtomicBoolean audioStarted = new AtomicBoolean(false);
        private volatile boolean answered = false;

        public InboundCall(String callUuid, String callerIdNumber, String callerIdName,
                           String destinationNumber, String audioFile) {
            this.callUuid = callUuid;
            this.callerIdNumber = callerIdNumber;
            this.callerIdName = callerIdName;
            this.destinationNumber = destinationNumber;
            this.audioFile = audioFile;
        }

        // Getters below are also used for the JSON representation of the API.
        public String getCallUuid() { return callUuid; }
        public String getCallerIdNumber() { return callerIdNumber; }
        public String getCallerIdName() { return callerIdName; }
        public String getDestinationNumber() { return destinationNumber; }
        public String getAudioFile() { return audioFile; }
        public boolean isAnswered() { return answered; }
        public void setAnswered(boolean answered) { this.answered = answered; }
        public long getStartTime() { return startTime; }
        public long getDuration() { return System.currentTimeMillis() - startTime; }

        // Internal helpers (not serialized as JSON).
        AtomicBoolean answerInFlight() { return answerInFlight; }
        AtomicBoolean audioStarted() { return audioStarted; }
        int answerAttempts() { return answerAttempts.get(); }
        int incrementAnswerAttempts() { return answerAttempts.incrementAndGet(); }

        @Override
        public String toString() {
            return "InboundCall{uuid=" + callUuid + ", from=" + callerIdNumber
                    + ", to=" + destinationNumber + ", answered=" + answered
                    + ", duration=" + getDuration() + "ms}";
        }
    }

    // Call state class
    public static class CallState {
        private final String destinationNumber;
        private final String callerIdName;
        private final String callerIdNumber;
        private final String audioFile;
        private String callUuid;
        private CallStatus status = CallStatus.INITIATED;
        private boolean audioPlaying = false;
        private boolean audioPlayed = false;
        private String hangupCause;
        private long startTime = System.currentTimeMillis();

        public CallState(String destinationNumber, String callerIdName, String callerIdNumber, String audioFile) {
            this.destinationNumber = destinationNumber;
            this.callerIdName = callerIdName;
            this.callerIdNumber = callerIdNumber;
            this.audioFile = audioFile;
        }

        public void updateFromEvent(CallEvent event) {
            switch (event.getEventType()) {
                case RINGING -> status = CallStatus.RINGING;
                case ANSWERED -> status = CallStatus.CONNECTED;
                case HANGUP -> {
                    status = CallStatus.COMPLETED;
                    hangupCause = event.getHangupCause();
                }
            }
        }

        // Getters and setters
        public String getDestinationNumber() { return destinationNumber; }
        public String getCallerIdName() { return callerIdName; }
        public String getCallerIdNumber() { return callerIdNumber; }
        public String getAudioFile() { return audioFile; }
        public String getCallUuid() { return callUuid; }
        public void setCallUuid(String callUuid) { this.callUuid = callUuid; }
        public CallStatus getStatus() { return status; }
        public void setStatus(CallStatus status) { this.status = status; }
        public boolean isAudioPlaying() { return audioPlaying; }
        public void setAudioPlaying(boolean audioPlaying) { this.audioPlaying = audioPlaying; }
        public boolean isAudioPlayed() { return audioPlayed; }
        public void setAudioPlayed(boolean audioPlayed) { this.audioPlayed = audioPlayed; }
        public String getHangupCause() { return hangupCause; }
        public long getStartTime() { return startTime; }
        public long getDuration() { return System.currentTimeMillis() - startTime; }

        @Override
        public String toString() {
            return "CallState{uuid=" + callUuid + ", to=" + destinationNumber + 
                   ", status=" + status + ", duration=" + getDuration() + "ms}";
        }
    }
}