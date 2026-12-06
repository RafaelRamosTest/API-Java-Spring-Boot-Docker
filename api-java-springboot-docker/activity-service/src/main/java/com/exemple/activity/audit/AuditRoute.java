package com.exemple.activity.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Set;

/** Normaliza rotas de auditoria para padrões conhecidos, evitando registrar IDs no caminho. */
public final class AuditRoute {

    private static final Set<String> ROUTES = Set.of(
            "/activities", "/activities/all", "/activities/{id}",
            "/activities/create", "/activities/update/{id}", "/auth/token"
    );
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH");

    /** Impede a instanciação desta classe de utilidade. */
    private AuditRoute() {
    }

    /** Extrai o método e o padrão de rota selecionado pelo Spring para a requisição. */
    public static String fromRequest(HttpServletRequest request) {
        // Usa o padrão selecionado pelo Spring em vez da URL concreta, que pode conter dados do usuário.
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return normalize(request.getMethod() + " " + (pattern != null ? pattern : ""));
    }

    /** Substitui IDs por marcadores e rotas fora da lista permitida por um valor genérico. */
    public static String normalize(String route) {
        if (route == null) {
            return null;
        }
        // Preserva apenas métodos conhecidos e separa o caminho para normalização.
        String[] parts = route.split(" ", 2);
        String method = parts.length == 2 && METHODS.contains(parts[0]) ? parts[0] + " " : "";
        String path = parts.length == 2 ? parts[1] : parts[0];
        // Substitui segmentos de ID por marcadores, sem confundir rotas fixas com IDs.
        if (path.matches("/activities/update/[^/]+")) {
            path = "/activities/update/{id}";
        } else if (path.matches("/activities/[^/]+")
                && !path.equals("/activities/all") && !path.equals("/activities/create")) {
            path = "/activities/{id}";
        }
        // Uma rota não reconhecida não é copiada para o registro de auditoria.
        return method + (ROUTES.contains(path) ? path : "[rota desconhecida]");
    }
}
