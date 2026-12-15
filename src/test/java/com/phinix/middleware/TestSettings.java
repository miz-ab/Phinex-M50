package com.phinix.middleware;

import com.phinix.middleware.config.MiddlewareProperties;
import java.io.IOException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Map;
import java.util.Properties;
import java.util.LinkedHashMap;

public final class TestSettings {
    private TestSettings() {}
    public static MiddlewareProperties properties() {
        Properties config = new Properties();
        try (var stream = TestSettings.class.getResourceAsStream("/application.properties")) { config.load(stream); }
        catch (IOException exception) { throw new IllegalStateException(exception); }
        Map<String, String> fieldMap = new LinkedHashMap<>();
        config.forEach((key, value) -> {
            String name = key.toString();
            if (name.startsWith("middleware.field-map.")) fieldMap.put(name.substring("middleware.field-map.".length()), value.toString());
        });
        return new MiddlewareProperties("EPICENTER-TEST", ZoneId.of("Africa/Nairobi"),
                new MiddlewareProperties.Serial(false, "TEST", 9600, 8, "NONE", 1, "NONE", Duration.ofMillis(20), Duration.ofMillis(100)),
                new MiddlewareProperties.Astm(240, true, 64000, 3, Duration.ofMillis(100), Duration.ofMillis(1000),
                        Duration.ofMillis(200), Duration.ofMillis(400), "PHINIX"),
                new MiddlewareProperties.Delivery("", "", "", Duration.ofSeconds(1), Duration.ofSeconds(1), 50),
                new MiddlewareProperties.Queue(3, Duration.ofMillis(20), Duration.ofMillis(100), Duration.ofSeconds(10)),
                fieldMap, "");
    }
    public static String result(String accession) {
        return "H|\\^&|||BD EpiCenter||||||||V1.00|20261211120000\r"
                + "P|1||PAT123||Example Patient\r"
                + "O|1|" + accession + "^1||^^^NMICID4^123456789012\r"
                + "R|1|^^^AST_MIC^123456789012^AM|INST_COMPLETE^<=4^S^S^S|||||F|||20261210120000|20261211120000\\20261211115900|PHOENIX^^^1^A01\r"
                + "C|1||Review retained comment|T\rL|1|N\r";
    }
}
