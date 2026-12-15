package com.phinix.middleware.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Map;

@Validated
@ConfigurationProperties("middleware")
public record MiddlewareProperties(
        @NotBlank String instrumentId,
        @NotNull ZoneId sourceZone,
        @Valid @NotNull Serial serial,
        @Valid @NotNull Astm astm,
        @Valid @NotNull Delivery delivery,
        @Valid @NotNull Queue queue,
        @NotNull Map<String, String> fieldMap,
        String apiKey) {

    public record Serial(boolean enabled, String port, @Min(300) int baudRate,
                         @Min(7) @Max(8) int dataBits, @NotBlank String parity,
                         @Min(1) @Max(2) int stopBits, @NotBlank String flowControl,
                         @NotNull Duration reconnectInitial, @NotNull Duration reconnectMax) {}

    public record Astm(@Min(1) @Max(240) int frameTextBytes, boolean packedFrames,
                       @Min(240) @Max(10485760) int maxMessageBytes,
                       @Min(1) @Max(20) int maxFrameAttempts,
                       @NotNull Duration ackTimeout, @NotNull Duration receiveTimeout,
                       @NotNull Duration busyBackoff, @NotNull Duration contentionBackoff,
                       @NotBlank String senderName) {}

    public record Delivery(String resultsUrl, String queriesUrl, String bearerToken,
                           @NotNull Duration connectTimeout, @NotNull Duration requestTimeout,
                           @Min(50) long pollMillis) {}

    public record Queue(@Min(1) int maxAttempts, @NotNull Duration retryInitial,
                        @NotNull Duration retryMax, @NotNull Duration lease) {}
}
