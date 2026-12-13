Audio files are played by FreeSWITCH, so they must exist ON THE FREESWITCH
SERVER (Raspberry Pi), not on the machine running this Spring Boot app.

Recommended format: WAV, 8kHz, mono, PCMU/PCMA (telephony native, no transcoding).

Steps:
1. Copy your file to the FreeSWITCH sounds directory on the Pi, e.g.:
     scp welcome.wav pi@192.168.1.108:/usr/local/freeswitch/sounds/en/us/callie/

2. Point the app at that server-side path in application.properties:
     freeswitch.audio.default-file=/usr/local/freeswitch/sounds/en/us/callie/welcome.wav

   (On some installs the sounds dir is /usr/share/freeswitch/sounds; check
    `fs_cli -x "global_getvar sounds_dir"`.)

3. Built-in FreeSWITCH sounds can be used directly, e.g.:
     /usr/local/freeswitch/sounds/en/us/callie/voicemail/8000/vm-goodbye.wav

You can also override the file per call via the API:
  POST /api/calls/initiate?destination=1001&audioFile=/usr/local/freeswitch/sounds/.../file.wav