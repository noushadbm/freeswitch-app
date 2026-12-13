package com.freeswitch.integration.esl;

import com.freeswitch.integration.config.FreeswitchProperties;
import com.freeswitch.integration.event.CallEvent;
import com.freeswitch.integration.event.CallEventType;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * FreeSWITCH Event Socket Library (ESL) client.
 *
 * <p>Uses a single reader loop (the "frame dispatcher") after the initial
 * handshake. This is important: ESL multiplexes command replies and events on
 * one socket, so only one thread may read from it. Command replies are handed to
 * the oldest waiting {@link CompletableFuture}; event frames are dispatched to
 * the registered {@link Consumer}.</p>
 */
@Component
public class EslClient {

    private static final Logger log = LoggerFactory.getLogger(EslClient.class);

    private final FreeswitchProperties properties;

    private Socket socket;
    private PrintWriter writer;
    private volatile BufferedReader reader;

    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean authenticated = new AtomicBoolean(false);

    private Thread eventListenerThread;

    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "esl-command-sender");
        t.setDaemon(true);
        return t;
    });

    private final java.util.concurrent.ScheduledExecutorService reconnectScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "esl-reconnect");
                t.setDaemon(true);
                return t;
            });
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);

    /** FIFO of command replies awaiting a response, in send order. */
    private final BlockingQueue<CompletableFuture<EslResponse>> pendingReplies = new LinkedBlockingQueue<>();

    private final Object writeLock = new Object();

    private volatile Consumer<CallEvent> eventHandler;

    @Autowired
    public EslClient(FreeswitchProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        // Connect off the main thread so the app always starts, even if FreeSWITCH is down.
        Thread connectThread = new Thread(() -> {
            try {
                connect();
            } catch (Exception e) {
                log.warn("Initial FreeSWITCH connection failed: {}", e.getMessage());
            }
        }, "esl-initial-connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    @PreDestroy
    public void shutdown() {
        disconnect();
        commandExecutor.shutdownNow();
        reconnectScheduler.shutdownNow();
    }

    public void setEventHandler(Consumer<CallEvent> eventHandler) {
        this.eventHandler = eventHandler;
    }

    public boolean isConnected() {
        return connected.get() && authenticated.get();
    }

    // ------------------------------------------------------------------
    // Connection lifecycle
    // ------------------------------------------------------------------

    public synchronized void connect() {
        if (connected.get()) {
            log.info("Already connected to FreeSWITCH");
            return;
        }

        try {
            log.info("Connecting to FreeSWITCH ESL at {}:{}",
                    properties.getEsl().getHost(), properties.getEsl().getPort());

            socket = new Socket();
            socket.connect(new InetSocketAddress(
                    properties.getEsl().getHost(), properties.getEsl().getPort()), 5000);
            socket.setSoTimeout(0);

            writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            connected.set(true);
            log.info("Connected to FreeSWITCH ESL");

            handshake();
            startEventListener();

        } catch (Exception e) {
            log.error("Failed to connect to FreeSWITCH ESL: {}", e.getMessage());
            connected.set(false);
            authenticated.set(false);
            closeQuietly();
            if (properties.getEsl().isAutoReconnect()) {
                scheduleReconnect();
            }
        }
    }

    /**
     * Perform the synchronous ESL handshake before starting the dispatcher:
     * read the auth/request banner, authenticate, subscribe to events.
     */
    private void handshake() throws IOException {
        // 1. Initial banner sent by FreeSWITCH on connect.
        Frame banner = readFrame();
        if (banner == null) {
            throw new IOException("No ESL banner received");
        }
        log.debug("ESL banner: {}", banner.headers.replace("\n", " | ").trim());

        // 2. Authenticate.
        log.info("Authenticating with FreeSWITCH...");
        writeRaw("auth " + properties.getEsl().getPassword());
        Frame authReply = readFrame();
        if (authReply == null || !authReply.raw.contains("+OK accepted")) {
            throw new IOException("Authentication failed: "
                    + (authReply == null ? "<no reply>" : authReply.raw.trim()));
        }
        authenticated.set(true);
        log.info("Successfully authenticated with FreeSWITCH");

        // 3. Subscribe to the call-related events we actually care about.
        String subscriptions = String.join(" ",
                "CHANNEL_CREATE",
                "CHANNEL_OUTGOING",
                "CHANNEL_PROGRESS",
                "CHANNEL_PROGRESS_MEDIA",
                "CHANNEL_RINGING",
                "CHANNEL_ANSWER",
                "CHANNEL_BRIDGE",
                "CHANNEL_UNBRIDGE",
                "CHANNEL_HANGUP",
                "CHANNEL_HANGUP_COMPLETE",
                "BACKGROUND_JOB");
        writeRaw("event plain " + subscriptions);
        Frame eventReply = readFrame();
        if (eventReply == null || !eventReply.raw.contains("+OK")) {
            throw new IOException("Failed to subscribe to events: "
                    + (eventReply == null ? "<no reply>" : eventReply.raw.trim()));
        }
        log.info("Subscribed to FreeSWITCH call events");
    }

    private void startEventListener() {
        eventListenerThread = new Thread(this::dispatchLoop, "esl-event-listener");
        eventListenerThread.setDaemon(true);
        eventListenerThread.start();
    }

    /**
     * Single reader loop: reads frames and routes them to either the event
     * handler (events) or the oldest pending command future (replies).
     */
    private void dispatchLoop() {
        log.info("ESL dispatcher started");
        try {
            Frame frame;
            while (connected.get() && (frame = readFrame()) != null) {
                if (isEventFrame(frame)) {
                    processEvent(frame);
                } else {
                    CompletableFuture<EslResponse> pending = pendingReplies.poll();
                    if (pending != null) {
                        pending.complete(new EslResponse(frame.raw, frame.body));
                    } else {
                        log.debug("Unsolicited/non-event frame: {}", frame.raw.trim());
                    }
                }
            }
            if (connected.get()) {
                log.warn("ESL stream ended");
                handleDisconnect();
            }
        } catch (IOException e) {
            if (connected.get()) {
                log.error("ESL dispatcher error: {}", e.getMessage());
                handleDisconnect();
            }
        }
    }

    private boolean isEventFrame(Frame frame) {
        if (frame.body != null && frame.body.contains("Event-Name:")) {
            return true;
        }
        return frame.headers.contains("Content-Type: text/event-plain")
                || frame.headers.contains("Content-Type: text/event-json")
                || frame.headers.contains("Content-Type: text/event-xml");
    }

    private void processEvent(Frame frame) {
        try {
            // Event headers live in the body for text/event-plain frames.
            String data = (frame.body != null && !frame.body.isEmpty()) ? frame.body : frame.headers;

            String eventName = headerValue(data, "Event-Name");
            String callUuid = headerValue(data, "Unique-ID");
            String eventSubclass = headerValue(data, "Event-Subclass");

            if (eventName == null) {
                return;
            }

            CallEventType eventType = parseEventType(eventName, eventSubclass);
            if (callUuid != null && eventType != null) {
                CallEvent callEvent = new CallEvent(callUuid, eventType, data);
                Consumer<CallEvent> handler = this.eventHandler;
                if (handler != null) {
                    handler.accept(callEvent);
                }
            }
            log.debug("Event received: {}", eventName);
        } catch (Exception e) {
            log.error("Error processing event: {}", e.getMessage(), e);
        }
    }

    private String headerValue(String data, String name) {
        for (String line : data.split("\n")) {
            if (line.startsWith(name + ":")) {
                String v = line.substring(name.length() + 1).trim();
                return decode(v);
            }
        }
        return null;
    }

    private String decode(String v) {
        // ESL event values are URL-encoded.
        if (v.indexOf('%') < 0) {
            return v;
        }
        try {
            return java.net.URLDecoder.decode(v, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return v;
        }
    }

    private CallEventType parseEventType(String eventName, String subclass) {
        return switch (eventName) {
            case "CHANNEL_CREATE" -> CallEventType.CHANNEL_CREATE;
            case "CHANNEL_ANSWER" -> CallEventType.ANSWERED;
            case "CHANNEL_HANGUP", "CHANNEL_HANGUP_COMPLETE" -> CallEventType.HANGUP;
            case "CHANNEL_BRIDGE" -> CallEventType.BRIDGED;
            case "CHANNEL_UNBRIDGE" -> CallEventType.UNBRIDGED;
            case "CHANNEL_RINGING" -> CallEventType.RINGING;
            case "CHANNEL_PROGRESS" -> CallEventType.PROGRESS;
            case "CHANNEL_PROGRESS_MEDIA" -> CallEventType.PROGRESS_MEDIA;
            case "CHANNEL_OUTGOING" -> CallEventType.OUTGOING;
            case "CUSTOM" -> {
                if ("sofia::ringing".equals(subclass)) yield CallEventType.RINGING;
                if ("conference::maintenance".equals(subclass)) yield CallEventType.CONFERENCE;
                yield CallEventType.CUSTOM;
            }
            default -> CallEventType.OTHER;
        };
    }

    // ------------------------------------------------------------------
    // Frame reading / writing
    // ------------------------------------------------------------------

    private Frame readFrame() throws IOException {
        BufferedReader r = this.reader;
        if (r == null) {
            return null;
        }

        StringBuilder headers = new StringBuilder();
        String line;
        boolean any = false;
        while ((line = r.readLine()) != null) {
            any = true;
            if (line.isEmpty()) {
                break;
            }
            headers.append(line).append("\n");
        }
        if (!any) {
            return null;
        }

        int contentLength = parseContentLength(headers.toString());
        String body = "";
        if (contentLength > 0) {
            char[] buf = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = r.read(buf, read, contentLength - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            body = new String(buf, 0, read);
        }
        return new Frame(headers.toString(), body);
    }

    private int parseContentLength(String headers) {
        for (String line : headers.split("\n")) {
            if (line.startsWith("Content-Length:")) {
                try {
                    return Integer.parseInt(line.substring("Content-Length:".length()).trim());
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    private void writeRaw(String command) throws IOException {
        synchronized (writeLock) {
            writer.print(command);
            writer.print("\n\n");
            writer.flush();
            if (writer.checkError()) {
                throw new IOException("Failed writing to ESL socket");
            }
        }
    }

    // ------------------------------------------------------------------
    // Command API
    // ------------------------------------------------------------------

    public EslResponse sendCommand(String command) {
        try {
            return sendCommandInternal(command);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted sending command: " + command, e);
        }
    }

    public CompletableFuture<EslResponse> sendCommandAsync(String command) {
        CompletableFuture<EslResponse> future = new CompletableFuture<>();
        commandExecutor.submit(() -> {
            try {
                future.complete(sendCommandInternal(command));
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    private EslResponse sendCommandInternal(String command) throws InterruptedException {
        if (!isConnected()) {
            throw new IllegalStateException("Not connected to FreeSWITCH");
        }

        CompletableFuture<EslResponse> future = new CompletableFuture<>();
        pendingReplies.add(future);

        try {
            writeRaw(command);
        } catch (IOException e) {
            pendingReplies.remove(future);
            handleDisconnect();
            throw new RuntimeException("Failed to send command: " + command, e);
        }

        try {
            return future.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            pendingReplies.remove(future);
            throw new RuntimeException("Timeout waiting for reply to: " + command, e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new RuntimeException("Command failed: " + command, e.getCause());
        }
    }

    // ------------------------------------------------------------------
    // High-level call operations
    // ------------------------------------------------------------------

    /**
     * Originate a call. We generate the channel UUID and pass it as
     * {@code origination_uuid}, so the UUID returned here is the same UUID
     * carried by every later CHANNEL_* event. The call is answered and parked.
     */
    public CompletableFuture<String> originateCall(String destinationNumber,
                                                   String callerIdName,
                                                   String callerIdNumber,
                                                   String channelUuid) {
        // Resolve the user's current registered contact (IP:port/transport).
        // A literal `sofia/internal/user@domain` does NOT do a registration
        // lookup and would INVITE the domain host itself.
        String lookup = "api sofia_contact " + destinationNumber + "@" + properties.getSip().getDomain();

        return sendCommandAsync(lookup).thenCompose(lookupResp -> {
            String contact = lookupResp.getBody().trim();

            // A user may have multiple contacts (comma separated); use the first.
            if (contact.contains(",")) {
                contact = contact.split(",")[0].trim();
            }

            String endpoint;
            if (contact.isEmpty() || contact.startsWith("error/")) {
                // Fallback: let the user/ endpoint resolve it (works even if the
                // contact string format changes between FreeSWITCH versions).
                log.warn("No registered contact for {} ({}); falling back to user/ endpoint",
                        destinationNumber, contact.isEmpty() ? "empty" : contact);
                endpoint = String.format("user/%s@%s", destinationNumber, properties.getSip().getDomain());
            } else {
                endpoint = contact;
            }

            String cmd = String.format(
                    "bgapi originate {origination_uuid=%s,origination_caller_id_name='%s',origination_caller_id_number='%s'}"
                            + "%s &park()",
                    channelUuid,
                    callerIdName,
                    callerIdNumber,
                    endpoint);

            return sendCommandAsync(cmd).thenApply(response -> {
                if (response.isSuccess()) {
                    log.info("Originate submitted for {} via [{}], UUID: {}",
                            destinationNumber, endpoint, channelUuid);
                    return channelUuid;
                }
                throw new RuntimeException("Failed to originate call: " + response.getRawResponse());
            });
        });
    }

    // uuid_* are FreeSWITCH API commands, so they MUST be sent via "api ".
    // Sending them bare returns "-ERR command not found".
    public CompletableFuture<Boolean> playAudio(String uuid, String audioFile) {
        return sendCommandAsync("api uuid_broadcast " + uuid + " " + audioFile + " aleg")
                .thenApply(EslResponse::isSuccess);
    }

    public CompletableFuture<Boolean> hangupCall(String uuid) {
        return sendCommandAsync("api uuid_kill " + uuid).thenApply(EslResponse::isSuccess);
    }

    public CompletableFuture<Boolean> answerCall(String uuid) {
        return sendCommandAsync("api uuid_answer " + uuid).thenApply(EslResponse::isSuccess);
    }

    // ------------------------------------------------------------------
    // Disconnect / reconnect
    // ------------------------------------------------------------------

    private void handleDisconnect() {
        connected.set(false);
        authenticated.set(false);
        closeQuietly();

        IllegalStateException ex = new IllegalStateException("Disconnected from FreeSWITCH");
        CompletableFuture<EslResponse> p;
        while ((p = pendingReplies.poll()) != null) {
            p.completeExceptionally(ex);
        }

        if (properties.getEsl().isAutoReconnect()) {
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!properties.getEsl().isAutoReconnect()) {
            return;
        }
        // Ensure only one retry is queued at a time, but always chain the next
        // attempt after the current one fails.
        if (!reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        int delay = properties.getEsl().getReconnectIntervalMs();
        reconnectScheduler.schedule(() -> {
            reconnectScheduled.set(false);
            try {
                log.info("Attempting to reconnect to FreeSWITCH...");
                connect();
            } catch (Exception e) {
                log.warn("Reconnect attempt failed: {}", e.getMessage());
                scheduleReconnect();
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    public synchronized void disconnect() {
        connected.set(false);
        authenticated.set(false);
        closeQuietly();
        log.info("Disconnected from FreeSWITCH");
    }

    private void closeQuietly() {
        try {
            if (writer != null) {
                writer.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (reader != null) {
                reader.close();
            }
        } catch (Exception ignored) {
        }
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Helper types
    // ------------------------------------------------------------------

    private static final class Frame {
        final String headers;
        final String body;
        final String raw;

        Frame(String headers, String body) {
            this.headers = headers;
            this.body = body;
            this.raw = headers + body;
        }
    }

    public static class EslResponse {
        private final String rawResponse;
        private final String body;
        private final boolean success;

        public EslResponse(String rawResponse) {
            this(rawResponse, "");
        }

        public EslResponse(String rawResponse, String body) {
            this.rawResponse = rawResponse == null ? "" : rawResponse;
            this.body = body == null ? "" : body;
            this.success = this.rawResponse.contains("+OK");
        }

        public String getRawResponse() {
            return rawResponse;
        }

        /** Body of the reply (e.g. the text returned by an {@code api} command). */
        public String getBody() {
            return body;
        }

        public boolean isSuccess() {
            return success;
        }

        @Override
        public String toString() {
            return "EslResponse{success=" + success + ", raw='" + rawResponse.trim() + "'}";
        }
    }
}