package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.response.AuthResponse;

public interface TokenService {
    RefreshResult refresh(String token);

    /**
     * The rotated tokens together with the persistence choice the replaced session was created with.
     *
     * <p>The flag has to travel back to the controller, because refresh() re-issues the refresh cookie
     * and a browser that was not remembered must not be handed a persistent one on rotation: that
     * would quietly turn a single-visit login into a seven-day session the first time an access token
     * happened to expire.
     *
     * @param tokens the new access token, and the new refresh token the cookie will carry
     * @param remembered whether the new cookie may outlive the browser
     */
    record RefreshResult(AuthResponse tokens, boolean remembered) {}
}
