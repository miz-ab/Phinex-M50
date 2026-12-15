package com.phinix.middleware.astm;

import java.util.regex.Pattern;

public record AstmDelimiters(char field, char repeat, char component, char escape) {
    public static final AstmDelimiters DEFAULT = new AstmDelimiters('|', '\\', '^', '&');
    public AstmDelimiters {
        String all = "" + field + repeat + component + escape;
        if (all.chars().distinct().count() != 4 || all.chars().anyMatch(c -> c < 33 || c > 126 || Character.isLetterOrDigit(c)))
            throw new IllegalArgumentException("Invalid ASTM delimiters");
    }
    public static AstmDelimiters fromHeader(String header) {
        if (header.length() < 5 || header.charAt(0) != 'H') throw new IllegalArgumentException("Missing ASTM header delimiters");
        return new AstmDelimiters(header.charAt(1), header.charAt(2), header.charAt(3), header.charAt(4));
    }
    public String[] split(String value, char delimiter) { return value.split(Pattern.quote(String.valueOf(delimiter)), -1); }
}
