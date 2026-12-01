package com.mzfuture.entire.checkpoint.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/// Checkpoint sync job and Git clone options.
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.checkpoint.sync")
public class CheckpointSyncProperties {

    /// Whether scheduled checkpoint sync is enabled
    private boolean enabled = true;

    /// Cron expression for scheduled sync (e.g. "0 */15 * * * ?" every 15 min)
    private String cron = "0 */15 * * * ?";

    /// Clone depth; 0 = full history, >0 = shallow (e.g. 500)
    private int cloneDepth = 0;
}
