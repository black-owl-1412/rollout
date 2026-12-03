package dev.rollout.server;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("rollout")
public record Settings(String adminToken, String sdkKey, Duration streamTimeout, int experimentPlannedSamples) {

    public Settings {
        // No default credentials: a server that starts with a known token is a server anyone can change.
        if (adminToken == null || adminToken.length() < 16) {
            throw new IllegalStateException("set ROLLOUT_ADMIN_TOKEN (at least 16 characters)");
        }
        if (sdkKey == null || sdkKey.length() < 16) {
            throw new IllegalStateException("set ROLLOUT_SDK_KEY (at least 16 characters)");
        }
        if (adminToken.equals(sdkKey)) {
            throw new IllegalStateException("the admin token and the SDK key must differ");
        }
    }
}
