package com.phinix.middleware.astm;

import com.phinix.middleware.config.MiddlewareProperties;
import org.springframework.stereotype.Component;

import java.util.*;

/** One-based BD field addresses, configurable to match EpiCenter's LIS Field Map. */
@Component
public class EpicenterFieldMap {
    public record Address(String record, int field, int repeat, int component) {
        static Address parse(String specification) {
            String[] parts = specification.split(",");
            if (parts.length != 4) throw new IllegalArgumentException("Field address requires record,field,repeat,component");
            var address = new Address(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
            if (!address.record.matches("[PORCQ]") || address.field < 3 || address.field > 100
                    || address.repeat < 1 || address.repeat > 100 || address.component < 1 || address.component > 100)
                throw new IllegalArgumentException("Invalid ASTM field address: " + specification);
            return address;
        }
    }
    private final Map<String, Address> addresses;
    public EpicenterFieldMap(MiddlewareProperties properties) {
        Map<String, Address> parsed = new LinkedHashMap<>();
        properties.fieldMap().forEach((name, value) -> parsed.put(name, Address.parse(value)));
        addresses = Map.copyOf(parsed);
    }
    public Address address(String name) {
        Address value = addresses.get(name);
        if (value == null) throw new IllegalArgumentException("Missing field mapping: " + name);
        return value;
    }
    public String read(AstmRecord record, String name, AstmDelimiters d) {
        Address a = address(name);
        if (!record.type().equals(a.record())) throw new IllegalArgumentException("Mapping record mismatch for " + name);
        String[] repeats = d.split(record.field(a.field()), d.repeat());
        if (a.repeat() > repeats.length) return "";
        String[] components = d.split(repeats[a.repeat() - 1], d.component());
        return a.component() > components.length ? "" : components[a.component() - 1].trim();
    }
    public List<List<String>> rawField(AstmRecord record, String name, AstmDelimiters d) {
        Address a = address(name);
        return Arrays.stream(d.split(record.field(a.field()), d.repeat()))
                .map(r -> List.copyOf(Arrays.asList(d.split(r, d.component())))).toList();
    }
    public Map<String, String> specification() {
        Map<String, String> result = new TreeMap<>();
        addresses.forEach((name, a) -> result.put(name, a.record + "," + a.field + "," + a.repeat + "," + a.component));
        return result;
    }
}
