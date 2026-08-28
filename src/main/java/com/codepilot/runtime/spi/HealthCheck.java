package com.codepilot.runtime.spi;

/**
 * Low-sensitivity health contract for runtime capabilities.
 *
 * <p>Implementations must expose only bounded numeric metrics. Exception messages,
 * configuration values, paths, prompts, and user content are not health data.</p>
 */
public interface HealthCheck {
    String id();

    HealthSnapshot healthSnapshot();
}
