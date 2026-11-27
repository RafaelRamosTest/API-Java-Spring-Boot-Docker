package com.exemple.activity.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Set;

public final class AuditRoute {

    private static final Set<String> ROUTES = Set.of(
            "/activities", "/activities/all", "/activities/{id}",
            "/activities/create", "/activities/update/{id}", "/auth/token"
    );
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH");

    private AuditRoute() {
    }

    public static String fromRequest(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return normalize(request.getMethod() + " " + (pattern != null ? pattern : ""));
    }

    public static String normalize(String route) {
        if (route == null) {
            return null;
        }
        String[] parts = route.split(" ", 2);
        String method = parts.length == 2 && METHODS.contains(parts[0]) ? parts[0] + " " : "";
        String path = parts.length == 2 ? parts[1] : parts[0];
        if (path.matches("/activities/update/[^/]+")) {
            path = "/activities/update/{id}";
        } else if (path.matches("/activities/[^/]+")
                && !path.equals("/activities/all") && !path.equals("/activities/create")) {
            path = "/activities/{id}";
        }
        return method + (ROUTES.contains(path) ? path : "[rota desconhecida]");
    }
}
