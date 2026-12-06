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

/** Produz respostas JSON padronizadas para falhas de autenticação e de autorização. */
@Component
public class SecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(SecurityErrorHandler.class);
    private final ObjectMapper mapper;
    private final BearerTokenAuthenticationEntryPoint entryPoint = new BearerTokenAuthenticationEntryPoint();
    private final BearerTokenAccessDeniedHandler deniedHandler = new BearerTokenAccessDeniedHandler();

    /** Recebe o serializador usado para escrever o corpo das respostas de segurança. */
    public SecurityErrorHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Trata falhas de autenticação, preservando a resposta Bearer apropriada sem expor detalhes sensíveis. */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException, ServletException {
        // Uma falha do serviço de autenticação representa indisponibilidade, não credencial inválida.
        if (exception instanceof AuthenticationServiceException) {
            log.atError().addKeyValue("errorType", exception.getClass().getName())
                    .log("Authentication service unavailable");
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            write(response, "Serviço indisponível",
                    "Não foi possível concluir a operação porque um serviço está indisponível.");
            return;
        }
        // Substitui detalhes da falha por erros bearer seguros, preservando a distinção 400/401.
        AuthenticationException safeException = new BadCredentialsException("Invalid bearer token");
        if (exception instanceof OAuth2AuthenticationException oauth) {
            boolean invalidRequest = "invalid_request".equals(oauth.getError().getErrorCode());
            safeException = new OAuth2AuthenticationException(new BearerTokenError(
                    invalidRequest ? "invalid_request" : "invalid_token",
                    invalidRequest ? HttpStatus.BAD_REQUEST : HttpStatus.UNAUTHORIZED, null, null));
        }
        // O entry point do Spring define status e cabeçalho WWW-Authenticate; depois criamos o JSON.
        entryPoint.commence(request, response, safeException);
        if (response.getStatus() == HttpStatus.BAD_REQUEST.value()) {
            write(response, "Requisição inválida", "O cabeçalho de autenticação é inválido.");
        } else {
            write(response, "Não autenticado", "Autenticação necessária ou inválida.");
        }
    }

    /** Delega o tratamento de acesso negado ao Spring Security e escreve o corpo JSON. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException, ServletException {
        // Preserva o status e os cabeçalhos bearer definidos pelo Spring antes de escrever o corpo.
        deniedHandler.handle(request, response, exception);
        write(response, "Acesso negado", "Você não tem permissão para acessar este recurso.");
    }

    /** Serializa o erro padronizado em UTF-8 usando o status já definido na resposta. */
    private void write(HttpServletResponse response, String error, String message) throws IOException {
        // ApiError inclui a correlação presente no MDC para relacionar a resposta aos logs.
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), ApiError.of(response.getStatus(), error, message));
    }
}
