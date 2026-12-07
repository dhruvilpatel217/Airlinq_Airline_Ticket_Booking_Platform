package com.airlinq.userservice.config;

import com.airlinq.userservice.enums.Role;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

public class HeaderAuthenticationFilter extends OncePerRequestFilter {

    private static final String USER_ID_HEADER = "X-User-Id";
    private static final String USER_EMAIL_HEADER = "X-User-Email";
    private static final String USER_ROLE_HEADER = "X-User-Role";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        String userId = request.getHeader(USER_ID_HEADER);
        String userEmail = request.getHeader(USER_EMAIL_HEADER);
        String userRole = request.getHeader(USER_ROLE_HEADER);

        /*
         * No user headers means there is no authenticated
         * gateway identity. Continue the request normally.
         */
        if (userId == null || userEmail == null || userRole == null) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            Long parsedUserId = Long.parseLong(userId);

            Role role = Role.valueOf(userRole.toUpperCase());

            SimpleGrantedAuthority authority =
                    new SimpleGrantedAuthority("ROLE_" + role.name());

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            parsedUserId,
                            null,
                            List.of(authority)
                    );

            authentication.setDetails(userEmail);

            SecurityContextHolder
                    .getContext()
                    .setAuthentication(authentication);

        } catch (IllegalArgumentException ex) {
            /*
             * Invalid user ID or role.
             * Do not create an authenticated SecurityContext.
             */
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }
}