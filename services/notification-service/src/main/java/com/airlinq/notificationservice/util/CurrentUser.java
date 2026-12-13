package com.airlinq.notificationservice.util;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class CurrentUser {
    public Long id() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Long id)) return null;
        return id;
    }

    public Long requireId() {
        Long id = id();
        if (id == null) throw new AccessDeniedException("AUTHENTICATION_REQUIRED");
        return id;
    }
}
