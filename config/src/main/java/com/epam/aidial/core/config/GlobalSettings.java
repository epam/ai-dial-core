package com.epam.aidial.core.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;
import java.util.Set;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GlobalSettings {
    private List<@NotNull String> globalInterceptors = List.of();
    private Set<@NotNull Integer> retriableErrorCodes = Set.of();
    @Valid
    private RateLimitSchedule rateLimitSchedule = new RateLimitSchedule();
    @Valid
    private SpendingLimits spendingLimits = new SpendingLimits();
    @Valid
    private AnalyticsConfig analytics = new AnalyticsConfig();

    // an explicit "analytics": null in a file or a manifest means the default: nobody is secured
    public void setAnalytics(AnalyticsConfig analytics) {
        this.analytics = analytics == null ? new AnalyticsConfig() : analytics;
    }
}
