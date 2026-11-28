package id.nitipyuk.shared.auth;

import java.util.Set;

/** Case-sensitive V1 authentication action names shared by the client and server. */
public final class AuthActions {
    public static final String REGISTER = "REGISTER";
    public static final String LOGIN = "LOGIN";
    public static final String LOGOUT = "LOGOUT";
    public static final String PROFILE_GET = "PROFILE_GET";
    public static final String PROFILE_UPDATE = "PROFILE_UPDATE";

    public static final Set<String> ALL = Set.of(REGISTER, LOGIN, LOGOUT, PROFILE_GET, PROFILE_UPDATE);

    private AuthActions() { }
}
