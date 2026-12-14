# FreeSWITCH Integration - Spring Boot Application

A Java 25 Spring Boot application that integrates with FreeSWITCH via ESL (Event Socket Library) to:
- Initiate calls to SIP extensions (VoIP apps on Android, iOS, Windows, Mac)
- Monitor call events (ringing, connected, hungup, etc.)
- Play audio after call is answered

## Prerequisites

- **Java 25** (or later)
- **Maven 3.9+**
- **FreeSWITCH** running on Raspberry Pi 4 (or any host)
- **VoIP clients** registered to FreeSWITCH (Linphone, Zoiper, etc.)

## FreeSWITCH Configuration

### 1. Enable Event Socket (ESL)

> Path notes: source builds use `/usr/local/freeswitch/conf/...`; Debian/apt
> installs (e.g. Raspberry Pi) use `/etc/freeswitch/...`. Sounds live under
> `/usr/share/freeswitch/sounds` on Debian.

Edit `autoload_configs/event_socket.conf.xml`:

```xml
<configuration name="event_socket.conf" description="Socket Client">
  <settings>
    <param name="nat-map" value="false"/>
    <param name="listen-ip" value="0.0.0.0"/>
    <param name="listen-port" value="8021"/>
    <param name="password" value="ClueCon"/>
    <param name="apply-inbound-acl" value="esl"/>
  </settings>
</configuration>
```

`listen-ip` must be `0.0.0.0` (not `::` or `127.0.0.1`) to accept remote
connections. Also, when `apply-inbound-acl` is omitted, `mod_event_socket`
defaults to `loopback.auto`, so only `127.0.0.1` is allowed and remote clients
get `Access Denied, go away.` Define an ACL in `autoload_configs/acl.conf.xml`:

```xml
<list name="esl" default="deny">
  <node type="allow" cidr="127.0.0.1/32"/>
  <node type="allow" cidr="192.168.0.0/24"/>
</list>
```

Then reload:

```bash
fs_cli -x "reloadacl"
fs_cli -x "reload mod_event_socket"
# verify from another host: nc -vz <freeswitch-ip> 8021
```

### 2. Configure SIP Profile (Internal)

Edit `sip_profiles/internal.xml`:

```xml
<profile name="internal">
  <settings>
    <param name="sip-port" value="5060"/>
    <param name="sip-ip" value="$${local_ip_v4}"/>
    <param name="rtp-ip" value="$${local_ip_v4}"/>
    <param name="context" value="default"/>
    <param name="ext-rtp-ip" value="$${local_ip_v4}"/>
    <param name="ext-sip-ip" value="$${local_ip_v4}"/>
  </settings>
</profile>
```

> **LAN-only tip:** if `vars.xml` sets `external_sip_ip`/`external_rtp_ip` to
> your public IP (auto-detected via STUN), LAN devices may get SDP/Contact with
> the public address. For a same-LAN deployment set them to the LAN IP:
> ```xml
> <X-PRE-PROCESS cmd="set" data="external_sip_ip=192.168.0.108"/>
> <X-PRE-PROCESS cmd="set" data="external_rtp_ip=192.168.0.108"/>
> ```
> then `fs_cli -x "reloadxml"` and restart the profile.

### 3. Create Extensions (Users)

Edit `/usr/local/freeswitch/conf/directory/default.xml` and add users:

```xml
<user id="1001">
  <params>
    <param name="password" value="1234"/>
    <param name="vm-password" value="1001"/>
  </params>
  <variables>
    <variable name="accountcode" value="1001"/>
    <variable name="user_context" value="default"/>
    <variable name="effective_caller_id_name" value="Extension 1001"/>
    <variable name="effective_caller_id_number" value="1001"/>
  </variables>
</user>

<user id="1002">
  <params>
    <param name="password" value="1234"/>
    <param name="vm-password" value="1002"/>
  </params>
  <variables>
    <variable name="accountcode" value="1002"/>
    <variable name="user_context" value="default"/>
    <variable name="effective_caller_id_name" value="Extension 1002"/>
    <variable name="effective_caller_id_number" value="1002"/>
  </variables>
</user>
```

### 4. Add Audio Files

Place your audio files in FreeSWITCH's sounds directory (path is resolved **on the
FreeSWITCH server**, not on the machine running the app):
```bash
# On FreeSWITCH server (Debian/apt layout)
sudo cp welcome.wav /usr/share/freeswitch/sounds/en/us/callie/
# confirm the path:
fs_cli -x "global_getvar sounds_dir"
```

Supported formats: **WAV (PCMU/PCMA, 8kHz, mono)** - native to FreeSWITCH, no transcoding needed.
FreeSWITCH ships many usable files, e.g.
`/usr/share/freeswitch/sounds/en/us/callie/ivr/8000/ivr-welcome_to_freeswitch.wav`.

### 5. Route the Inbound Extension (Zoiper -> App)

The app listens for calls coming **in** from a softphone (e.g. Zoiper) to one
or more extensions and plays the configured audio. By default the app expects
extension **5000**.

Add a dialplan file on the FreeSWITCH server so calls to `5000` are answered
and parked (the app then plays the audio through ESL):

`/etc/freeswitch/dialplan/default/05_springboot_inbound.xml` (Debian/apt) or
`/usr/local/freeswitch/conf/dialplan/default/05_springboot_inbound.xml`
(source build):

```xml
<include>
  <extension name="springboot_inbound">
    <condition field="destination_number" expression="^5000$">
      <action application="answer"/>
      <action application="park"/>
    </condition>
  </extension>
</include>
```

Then reload the dialplan:

```bash
fs_cli -x "reloadxml"
# verify the extension is loaded:
fs_cli -x "xml_locate dialplan" | grep -A4 -i springboot_inbound
```

> The file must live **inside** `dialplan/default/` (the `default.xml`
> configuration includes `default/*.xml`). A file left in `/root`, in
> `/etc/freeswitch/dialplan/` itself, or in another directory is never loaded.
> Confirm the config root with `fs_cli -x "global_getvar conf_dir"` (usually
> `/etc/freeswitch` on Debian/apt, `/usr/local/freeswitch/conf` on source builds).

> `answer` makes sure the call is connected before the app broadcasts the audio
> (so the `CHANNEL_ANSWER` event fires). `park` keeps the call alive with no
> other endpoint required. If you leave out `answer`, the app can answer it via
> `freeswitch.inbound.auto-answer=true` (it sends `uuid_answer`).
>
> To handle several extensions, use a regex such as `^(5000|5001)$` and set
> `freeswitch.inbound.extension=5000,5001`. Leave `freeswitch.inbound.extension`
> blank to have the app handle **every** inbound call.
>
> If you prefer calling an existing registered extension (e.g. `1001`) instead
> of a dedicated one, set `freeswitch.inbound.extension=1001` and
> `freeswitch.inbound.auto-answer=false`. The app logs the call and plays the
> audio to the caller once that extension is answered.

### 6. Restart FreeSWITCH

```bash
sudo systemctl restart freeswitch
# or
fs_cli -x "reloadxml" && fs_cli -x "sofia restart"
```

## Application Configuration

Edit `src/main/resources/application.properties`:

```properties
# FreeSWITCH ESL Configuration
freeswitch.esl.host=192.168.0.108         # Your Raspberry Pi IP
freeswitch.esl.port=8021                   # ESL port
freeswitch.esl.password=ClueCon            # ESL password

# FreeSWITCH SIP Configuration
freeswitch.sip.profile=internal            # SIP profile name
freeswitch.sip.domain=192.168.0.108        # FreeSWITCH IP / domain
freeswitch.sip.port=5060                   # SIP port (informational)

# Caller ID used when the request does not supply one
freeswitch.caller-id.name=SpringBoot
freeswitch.caller-id.number=9999

# Audio Configuration (path ON THE FREESWITCH SERVER)
freeswitch.audio.default-file=/usr/share/freeswitch/sounds/en/us/callie/ivr/8000/ivr-welcome_to_freeswitch.wav

# Inbound calls (softphone such as Zoiper dials an extension on FreeSWITCH)
freeswitch.inbound.extension=5000             # destination extension(s), comma separated
freeswitch.inbound.auto-answer=true           # answer via ESL if the dialplan did not
freeswitch.inbound.audio-file=                # blank = use freeswitch.audio.default-file
```

## Building and Running

The build produces an **executable** Spring Boot JAR (Spring Boot 3.5.0, Java 25).

```bash
# Build (runs tests + repackages the executable jar)
mvn clean package

# Run
java -jar target/freeswitch-integration-1.0.0-SNAPSHOT.jar

# Run with a different FreeSWITCH host/credentials
java -jar target/freeswitch-integration-1.0.0-SNAPSHOT.jar \
  --freeswitch.esl.host=192.168.1.108 \
  --freeswitch.esl.password=ClueCon \
  --freeswitch.sip.domain=192.168.1.108
```

The application starts on **port 8080** within ~2 seconds and **does not block
startup** if FreeSWITCH is unreachable — it retries the ESL connection every 5s.

## API Endpoints

### Initiate a Call
```bash
curl -X POST "http://localhost:8080/api/calls/initiate?destination=1001&callerIdName=TestApp&callerIdNumber=9999"
```

Response:
```json
{
  "callUuid": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
  "status": "INITIATED",
  "message": "Call initiated successfully"
}
```

### Play Audio to Active Call
```bash
curl -X POST "http://localhost:8080/api/calls/a1b2c3d4-e5f6-7890-abcd-ef1234567890/audio?audioFile=/usr/local/freeswitch/sounds/en/us/callie/another.wav"
```

### Hangup Call
```bash
curl -X POST "http://localhost:8080/api/calls/a1b2c3d4-e5f6-7890-abcd-ef1234567890/hangup"
```

### Get Call State
```bash
curl "http://localhost:8080/api/calls/a1b2c3d4-e5f6-7890-abcd-ef1234567890"
```

### Get All Active Calls
```bash
curl "http://localhost:8080/api/calls"
```

### Get Active Inbound Calls
```bash
curl "http://localhost:8080/api/calls/inbound"
```
Shows calls that a softphone dialed in to the app's configured inbound
extension(s), e.g.:
```json
{
  "5f0c...": {
    "callUuid": "5f0c...",
    "callerIdNumber": "1001",
    "callerIdName": "Zoiper",
    "destinationNumber": "5000",
    "audioFile": "/usr/share/freeswitch/sounds/en/us/callie/ivr/8000/ivr-welcome_to_freeswitch.wav",
    "answered": true,
    "startTime": 1734200000000,
    "duration": 4200
  }
}
```

### Health Check
```bash
curl "http://localhost:8080/api/calls/health"
```

### ESL Connection Status
```bash
curl "http://localhost:8080/api/calls/esl/status"
# {"connected":true,"status":"CONNECTED","timestamp":...}
```

### Inbound Call Flow (Zoiper -> extension)

1. A softphone (e.g. Zoiper mobile) dials the inbound extension (default
   `5000`). FreeSWITCH matches the dialplan entry and executes `answer` +
   `park`.
2. The app receives `CHANNEL_CREATE` / `CHANNEL_ANSWER` events over ESL and
   logs an `INCOMING CALL RECEIVED` banner with caller ID, dialed extension,
   channel name and UUID.
3. On `CHANNEL_ANSWER` (or as a fallback via `uuid_answer` when auto-answer is
   enabled), the app runs
   `api uuid_broadcast <uuid> <audio-file> aleg`, using
   `freeswitch.inbound.audio-file` or `freeswitch.audio.default-file` — the same
   audio used by the API-initiated flow.
4. `CHANNEL_HANGUP` removes the call from the inbound call list.

### Outbound Call Flow (API -> extension)

1. The app looks up the user's current **registered contact** with
   `api sofia_contact <ext>@<domain>` and originates `bgapi originate` to that
   exact contact URI, with a **client-generated UUID** (`origination_uuid`).
   - Why: `sofia/internal/<ext>@<domain>` is treated as a literal SIP URI and
     FreeSWITCH INVITEs the domain host itself (typically the Pi) instead of the
     phone. Resolving the contact (or `user/<ext>`) is what actually rings the
     device. The contact approach preserves `origination_uuid`, so the UUID
     returned by the API matches every later event.
2. The call is answered and **parked** on the FreeSWITCH side.
3. On the `ANSWERED` event the app runs
   `api uuid_broadcast <uuid> <audio-file> alleg` to play the audio.
   - Note: `uuid_*` are **API commands** and must be sent with the `api ` prefix;
     a bare `uuid_broadcast ...` returns `-ERR command not found`.
4. `HANGUP` removes the call from the active set.

## Event Logging

The application logs all call events to console. An incoming call from Zoiper
looks like this:

```
=== CALL EVENT ===
UUID: 5f0c1c2e-...
Event: CHANNEL_CREATE (Channel Created)
Timestamp: 2026-12-14T09:15:01Z
Direction: inbound
Incoming: Zoiper <1001> -> extension 5000
  -> Channel created for call
==================
### INCOMING CALL RECEIVED ###
Caller: Zoiper <1001>
Dialed extension: 5000
Channel: sofia/internal/1001@192.168.0.108:5060
Context: default
UUID: 5f0c1c2e-...
Auto-answer enabled for this call: true
Audio to play: .../ivr/8000/ivr-welcome_to_freeswitch.wav
###############################

=== CALL EVENT ===
UUID: 5f0c1c2e-...
Event: ANSWERED (Call Answered/Connected)
Timestamp: 2026-12-14T09:15:01Z
Direction: inbound
Incoming: Zoiper <1001> -> extension 5000
  -> INCOMING CALL ANSWERED
==================
Incoming call 5f0c1c2e-... answered, playing audio: .../ivr-welcome_to_freeswitch.wav
Audio playback started for incoming call 5f0c1c2e-...
```

And an API-initiated call:

```
=== CALL EVENT ===
UUID: aab8a7f8-75f9-4fa1-b3f7-0ff44a438cc8
Event: PROGRESS (Call Progress)
Timestamp: 2026-12-13T16:32:48Z
  -> Target is ringing / call in progress
==================

=== CALL EVENT ===
UUID: aab8a7f8-75f9-4fa1-b3f7-0ff44a438cc8
Event: ANSWERED (Call Answered/Connected)
Timestamp: 2026-12-13T16:32:52Z
  -> CALL CONNECTED! Target answered
Call answered, playing audio: .../ivr/8000/ivr-welcome_to_freeswitch.wav
Audio playback completed
==================

=== CALL EVENT ===
UUID: aab8a7f8-75f9-4fa1-b3f7-0ff44a438cc8
Event: HANGUP (Call Hung Up)
Timestamp: 2026-12-13T16:33:05Z
  -> CALL HUNG UP. Cause: NORMAL_CLEARING
==================
```

## VoIP Client Setup

Configure your VoIP app (Linphone, Zoiper, etc.) with:
- **Server/Domain**: `192.168.0.108` (FreeSWITCH IP)
- **Port**: `5060`
- **Username**: `1001` (or your extension)
- **Password**: `1234` (from directory/default.xml)
- **Transport**: UDP (or TCP/TLS)

Confirm it is registered on the Pi:
```bash
fs_cli -x "show registrations"
fs_cli -x "sofia_contact 1001@192.168.0.108"
```

## Troubleshooting

### Connection Refused / Connect timed out
- Check FreeSWITCH is running: `fs_cli -x "status"`
- Verify ESL port 8021 is listening: `netstat -tlnp | grep 8021`
- Check firewall on the Pi: `sudo ufw allow 8021`
- Confirm `listen-ip` is `0.0.0.0` (not `127.0.0.1`) in `event_socket.conf.xml`
- From your Mac, test reachability: `nc -vz 192.168.1.108 8021`
- Check the app's view: `curl http://localhost:8080/api/calls/esl/status`
  (shows `CONNECTED`/`DISCONNECTED` — the app keeps retrying every 5s)

### `Access Denied, go away.` on ESL connect
- `mod_event_socket` is applying its default `loopback.auto` ACL. Set
  `<param name="apply-inbound-acl" value="esl"/>` and add the `esl` list (see
  section 1), then `fs_cli -x "reloadacl"` + `fs_cli -x "reload mod_event_socket"`.

### Phone rings / INVITE goes to the FreeSWITCH host itself
- An endpoint like `sofia/internal/1001@<ip>:5060` (or even without the port) is
  treated as a **literal SIP URI**, so FreeSWITCH INVITEs `<ip>:5060` instead of
  the phone's registered contact. The app avoids this by resolving
  `sofia_contact <ext>@<domain>` first. Verify with:
  `fs_cli -x "sofia_contact 1001@192.168.0.108"`.

### Call connects but no audio
- `uuid_*` are **API commands**; they must be sent as `api uuid_broadcast ...`.
  A bare `uuid_broadcast ...` returns `-ERR command not found`. Test manually:
  ```bash
  fs_cli -x "api uuid_broadcast <uuid> /usr/share/freeswitch/sounds/en/us/callie/ivr/8000/ivr-welcome_to_freeswitch.wav aleg"
  ```
- Ensure the WAV exists on the FreeSWITCH server:
  `fs_cli -x "global_getvar sounds_dir"`
- Check RTP ports are open (16384-32768); check codecs with `show channels`.
- Check FreeSWITCH logs: `/var/log/freeswitch/freeswitch.log` (Debian).

### Incoming call rings forever / no audio after dialing 5000
- Confirm the dialplan entry is loaded:
  `fs_cli -x "xml_locate dialplan" | grep -A4 -i springboot_inbound`
  (note: `show dialplan` only lists dialplan modules, not extensions)
- Make sure the destination number matches
  `freeswitch.inbound.extension` (default `5000`). Calls to other extensions are
  logged but not handled.
- Check the app logs for `### INCOMING CALL RECEIVED ###`. If it never appears,
  the app is not receiving events: verify `/api/calls/esl/status` is
  `CONNECTED` and the ESL ACL allows your app host.
- Confirm the audio file exists on the FreeSWITCH server and is readable by the
  `freeswitch` user:
  `fs_cli -x "file_exists <audio-file>"` or `ls -l <audio-file>`.
- Test playback manually while the call is parked:
  `fs_cli -x "uuid_broadcast <uuid> <audio-file> aleg"`.

### `NO_USER_RESPONSE` / `USER_BUSY`
- The phone received the INVITE but did not answer (or is busy/DND). Confirm the
  softphone app is open, not in DND/another call. SIP trace:
  `fs_cli -x "sofia profile internal siptrace on"`, place a call, read
  `/var/log/freeswitch/freeswitch.log`.

### Authentication Failed
- Verify ESL password matches `event_socket.conf.xml`
- Default is `ClueCon`

## Project Structure

```
src/main/java/com/freeswitch/integration/
├── FreeswitchIntegrationApplication.java  # Main entry point
├── config/
│   └── FreeswitchProperties.java          # Configuration binding
├── controller/
│   └── CallController.java                # REST API endpoints
├── esl/
│   └── EslClient.java                     # ESL connection & protocol
├── event/
│   ├── CallEvent.java                     # Call event model
│   └── CallEventType.java                 # Event type enum
└── service/
    └── CallService.java                   # Business logic & event handling
```

## License

MIT License