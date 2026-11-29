package com.exemple.activity.exception;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class SecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(SecurityErrorHandler.class);
    private final ObjectMapper mapper;
    private final BearerTokenAuthenticationEntryPoint entryPoint = new BearerTokenAuthenticationEntryPoint();
    private final BearerTokenAccessDeniedHandler deniedHandler = new BearerTokenAccessDeniedHandler();

    public SecurityErrorHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException, ServletException {
        if (exception instanceof AuthenticationServiceException) {
            log.atError().addKeyValue("errorType", exception.getClass().getName())
                    .log("Authentication service unavailable");
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            write(response, "Serviço indisponível",
                    "Não foi possível concluir a operação porque um serviço está indisponível.");
            return;
        }
        AuthenticationException safeException = new BadCredentialsException("Invalid bearer token");
        if (exception instanceof OAuth2AuthenticationException oauth) {
            boolean invalidRequest = "invalid_request".equals(oauth.getError().getErrorCode());
            safeException = new OAuth2AuthenticationException(new BearerTokenError(
                    invalidRequest ? "invalid_request" : "invalid_token",
                    invalidRequest ? HttpStatus.BAD_REQUEST : HttpStatus.UNAUTHORIZED, null, null));
        }
        entryPoint.commence(request, response, safeException);
        if (response.getStatus() == HttpStatus.BAD_REQUEST.value()) {
            write(response, "Requisição inválida", "O cabeçalho de autenticação é inválido.");
        } else {
            write(response, "Não autenticado", "Autenticação necessária ou inválida.");
        }
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException, ServletException {
        deniedHandler.handle(request, response, exception);
        write(response, "Acesso negado", "Você não tem permissão para acessar este recurso.");
    }

    private void write(HttpServletResponse response, String error, String message) throws IOException {
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), ApiError.of(response.getStatus(), error, message));
    }
}
