package dev.rollout.server;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Two credentials, two scopes. The admin token changes flags ({@code /api}); the SDK key, which ships inside
 * applications and so must be assumed to leak, can only read flags and send metrics ({@code /sdk}).
 */
@Component
public class Auth extends OncePerRequestFilter {

    /** Who made a change, for the audit log. Set by the dashboard and the git sync; defaults to "admin". */
    public static final String ACTOR_HEADER = "X-Actor";

    /** Request attribute holding the actor. */
    public static final String ACTOR = "rollout.actor";

    private static final Pattern ACTOR_FORMAT = Pattern.compile("^[\\w .@:/-]{1,80}$");

    private final byte[] adminToken;
    private final byte[] sdkKey;

    public Auth(Settings settings) {
        this.adminToken = settings.adminToken().getBytes(StandardCharsets.UTF_8);
        this.sdkKey = settings.sdkKey().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        byte[] required = path.startsWith("/api/") ? adminToken : path.startsWith("/sdk/") ? sdkKey : null;
        if (required != null && !MessageDigest.isEqual(required, bearer(request))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/problem+json");
            response.getWriter()
                    .write("{\"status\":401,\"title\":\"Unauthorized\",\"detail\":\"missing or wrong bearer token\"}");
            return;
        }
        String actor = request.getHeader(ACTOR_HEADER);
        request.setAttribute(ACTOR, actor != null && ACTOR_FORMAT.matcher(actor).matches() ? actor : "admin");
        chain.doFilter(request, response);
    }

    private static byte[] bearer(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith("Bearer ")) return new byte[0];
        return header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8);
    }
}
