package com.phinix.middleware.astm;

import java.util.Arrays;
import java.util.List;

public record AstmRecord(String type, List<String> fields, String raw) {
    public static AstmRecord parse(String raw, AstmDelimiters d) {
        List<String> fields = List.copyOf(Arrays.asList(d.split(raw, d.field())));
        if (fields.getFirst().length() != 1) throw new IllegalArgumentException("Invalid ASTM record type");
        return new AstmRecord(fields.getFirst(), fields, raw);
    }
    public String field(int oneBased) { return oneBased <= fields.size() ? fields.get(oneBased - 1) : ""; }
}
