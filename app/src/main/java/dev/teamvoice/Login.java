package dev.teamvoice;

final class Login {
    final ServerBook.Profile profile;
    final PasswordStore.Entry server, channel;

    Login(ServerBook.Profile profile, PasswordStore.Entry server, PasswordStore.Entry channel) {
        this.profile = profile;
        this.server = server;
        this.channel = channel;
    }

    boolean matches() {
        return profile.key().equals(server.scope) && profile.roomKey().equals(channel.scope)
                && (server.pin.isEmpty() || channel.pin.isEmpty() || server.pin.equals(channel.pin));
    }

    String pin() { return server.pin.isEmpty() ? channel.pin : server.pin; }
}
