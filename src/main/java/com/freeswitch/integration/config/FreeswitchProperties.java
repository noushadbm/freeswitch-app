package com.freeswitch.integration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "freeswitch")
public class FreeswitchProperties {

    private Esl esl = new Esl();
    private Sip sip = new Sip();
    private Audio audio = new Audio();

    public Esl getEsl() { return esl; }
    public void setEsl(Esl esl) { this.esl = esl; }
    public Sip getSip() { return sip; }
    public void setSip(Sip sip) { this.sip = sip; }
    public Audio getAudio() { return audio; }
    public void setAudio(Audio audio) { this.audio = audio; }

    public static class Esl {
        private String host = "192.168.1.100";
        private int port = 8021;
        private String password = "ClueCon";
        private boolean autoReconnect = true;
        private int reconnectIntervalMs = 5000;

        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public boolean isAutoReconnect() { return autoReconnect; }
        public void setAutoReconnect(boolean autoReconnect) { this.autoReconnect = autoReconnect; }
        public int getReconnectIntervalMs() { return reconnectIntervalMs; }
        public void setReconnectIntervalMs(int reconnectIntervalMs) { this.reconnectIntervalMs = reconnectIntervalMs; }
    }

    public static class Sip {
        private String profile = "internal";
        private String domain = "192.168.1.100";
        private int port = 5060;

        public String getProfile() { return profile; }
        public void setProfile(String profile) { this.profile = profile; }
        public String getDomain() { return domain; }
        public void setDomain(String domain) { this.domain = domain; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
    }

    public static class Audio {
        private String defaultFile = "src/main/resources/audio/welcome.wav";
        private int sampleRate = 8000;
        private int channels = 1;

        public String getDefaultFile() { return defaultFile; }
        public void setDefaultFile(String defaultFile) { this.defaultFile = defaultFile; }
        public int getSampleRate() { return sampleRate; }
        public void setSampleRate(int sampleRate) { this.sampleRate = sampleRate; }
        public int getChannels() { return channels; }
        public void setChannels(int channels) { this.channels = channels; }
    }
}