package dev.teamvoice;

import java.net.IDN;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Endpoint {
    final String host;
    final int port;

    private Endpoint(String host, int port) {
        this.host = host;
        this.port = port;
    }

    String scope() {
        return "server:" + host.toLowerCase(java.util.Locale.ROOT) + ":" + port;
    }

    static Endpoint parse(String input) {
        String value = input.trim();
        if (value.chars().filter(c -> c == ':').count() > 1 && !value.startsWith("[")) {
            value = "[" + value + "]";
        }
        Matcher match = Pattern.compile("(?:\\[([a-fA-F0-9:.]+)\\]|([^:/?#@\\s]+))(?::([0-9]{1,5}))?").matcher(value);
        if (!match.matches()) throw new IllegalArgumentException();
        String host = match.group(1) != null ? match.group(1) : IDN.toASCII(match.group(2), IDN.USE_STD3_ASCII_RULES);
        int port = match.group(3) == null ? 9987 : Integer.parseInt(match.group(3));
        if (host.isEmpty() || host.length() > 253 || port < 1 || port > 65535) {
            throw new IllegalArgumentException();
        }
        return new Endpoint(host, port);
    }
}
