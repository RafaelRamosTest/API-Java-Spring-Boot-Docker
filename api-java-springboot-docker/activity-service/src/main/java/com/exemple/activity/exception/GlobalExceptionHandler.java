package com.exemple.activity.exception;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityProducer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.time.Instant;
import java.util.Map;

/** Centraliza respostas de erro dos controllers e registra falhas para observabilidade e auditoria. */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private final ActivityProducer activityProducer;
    private final ObjectMapper mapper;

    /** Recebe o produtor Kafka e o serializador usados na auditoria de erros. */
    public GlobalExceptionHandler(ActivityProducer activityProducer, ObjectMapper mapper) {
        this.activityProducer = activityProducer;
        this.mapper = mapper;
    }

    /** Converte a ausência de uma atividade em resposta HTTP 404. */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Object> handleNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return respond(ex, request, HttpStatus.NOT_FOUND, "Atividade não encontrada",
                "A atividade solicitada não foi encontrada.");
    }

    /** Retorna conflito sem revelar informações da atividade existente. */
    @ExceptionHandler(DuplicateActivityTitleException.class)
    public ResponseEntity<Object> handleDuplicateTitle(DuplicateActivityTitleException ex, HttpServletRequest request) {
        return respond(ex, request, HttpStatus.CONFLICT, "Título já existente",
                "Já existe uma atividade com este título.");
    }

    /** Converte um cabeçalho de simulação inválido em resposta HTTP 400. */
    @ExceptionHandler(InvalidMockErrorException.class)
    public ResponseEntity<Object> handleInvalidMockError(InvalidMockErrorException ex, HttpServletRequest request) {
        return respond(ex, request, HttpStatus.BAD_REQUEST, "Requisição inválida",
                "O cabeçalho X-Mock-Error deve ser 500 ou 503.");
    }

    /** Converte falhas de disponibilidade das dependências em resposta HTTP 503. */
    @ExceptionHandler({DependencyUnavailableException.class, DataAccessResourceFailureException.class,
            TransientDataAccessResourceException.class})
    public ResponseEntity<Object> handleUnavailable(Exception ex, HttpServletRequest request) {
        if (ex instanceof KafkaConfirmationException confirmation) {
            log.atWarn().addKeyValue("operationId", confirmation.getOperationId())
                    .log("Kafka confirmation uncertain; operation requires monitoring");
            recordFailure(ex, request, HttpStatus.SERVICE_UNAVAILABLE.value());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiError.withOperation(503,
                    "Serviço indisponível",
                    "Não foi possível concluir a operação porque um serviço está indisponível.",
                    confirmation.getOperationId()));
        }
        return respond(ex, request, HttpStatus.SERVICE_UNAVAILABLE, "Serviço indisponível",
                "Não foi possível concluir a operação porque um serviço está indisponível.");
    }

    /** Propaga erros de autenticação e autorização para o tratamento do Spring Security. */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    public void propagateSecurityExceptions(RuntimeException ex) {
        throw ex;
    }

    /** Trata exceções não específicas com uma resposta HTTP 500 sem expor detalhes internos. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleInternalServerErrorException(Exception ex, HttpServletRequest request) {
        return respond(ex, request, HttpStatus.INTERNAL_SERVER_ERROR, "Erro interno no servidor",
                "Não foi possível concluir a operação.");
    }

    /** Padroniza erros tratados pelo Spring MVC, preservando status e cabeçalhos da resposta. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // Sem requisição servlet, mantém o comportamento padrão da classe do Spring MVC.
        if (!(request instanceof ServletWebRequest servletRequest)) {
            return super.handleExceptionInternal(ex, body, headers, status, request);
        }
        // Seleciona mensagens públicas sem expor detalhes internos da exceção.
        String error;
        String message;
        if (ex instanceof MethodArgumentNotValidException) {
            error = "Erro de validação";
            message = "Os dados informados são inválidos.";
        } else if (ex instanceof HttpMessageNotReadableException) {
            error = "Requisição inválida";
            message = "O corpo da requisição é inválido ou está ausente.";
        } else if (status.value() == 404) {
            error = "Recurso não encontrado";
            message = "O recurso solicitado não foi encontrado.";
        } else if (status.value() == 405) {
            error = "Método não permitido";
            message = "O método HTTP não é permitido para este recurso.";
        } else if (status.value() == 415) {
            error = "Tipo de conteúdo não suportado";
            message = "O tipo de conteúdo da requisição não é suportado.";
        } else if (status.value() == 503) {
            error = "Serviço indisponível";
            message = "Não foi possível concluir a operação porque um serviço está indisponível.";
        } else if (status.is4xxClientError()) {
            error = "Requisição inválida";
            message = "Não foi possível processar a requisição.";
        } else {
            error = "Erro interno no servidor";
            message = "Não foi possível concluir a operação.";
        }
        // Preserva o status e os cabeçalhos fornecidos pelo Spring na resposta padronizada.
        recordFailure(ex, servletRequest.getRequest(), status.value());
        return new ResponseEntity<>(ApiError.of(status.value(), error, message), headers, status);
    }

    /** Registra a falha e cria uma resposta com o corpo de erro padronizado. */
    private ResponseEntity<Object> respond(Exception ex, HttpServletRequest request, HttpStatus status,
                                            String error, String message) {
        recordFailure(ex, request, status.value());
        return ResponseEntity.status(status).body(ApiError.of(status.value(), error, message));
    }

    /** Registra a falha e tenta publicá-la para auditoria sem impedir a resposta se o envio falhar. */
    private void recordFailure(Exception ex, HttpServletRequest request, int statusCode) {
        // Distingue erros do servidor dos erros de cliente e inclui a causa apenas no 500.
        if (statusCode >= 500) {
            var logEvent = log.atError().addKeyValue("httpStatus", statusCode)
                    .addKeyValue("errorType", ex.getClass().getName());
            if (statusCode == HttpStatus.INTERNAL_SERVER_ERROR.value()) {
                logEvent.setCause(ex);
            }
            logEvent.log("HTTP request failed");
        } else {
            log.atWarn().addKeyValue("httpStatus", statusCode)
                    .addKeyValue("errorType", ex.getClass().getName()).log("HTTP request failed");
        }
        // A auditoria é uma tentativa independente: sua falha não substitui a resposta original.
        try {
            publishErrorLog(request, ex, statusCode);
        } catch (JsonProcessingException | RuntimeException e) {
            log.atError().addKeyValue("httpStatus", statusCode)
                    .addKeyValue("errorType", e.getClass().getName()).log("Failed to publish exception audit");
        }
    }

    /** Monta e publica no Kafka um evento de auditoria com contexto da requisição e do usuário. */
    private void publishErrorLog(HttpServletRequest request, Exception exception, int statusCode)
            throws JsonProcessingException {
        // Recupera o sujeito do JWT autenticado, quando disponível, e classifica a operação HTTP.
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String userId = authentication instanceof JwtAuthenticationToken jwt ? jwt.getToken().getSubject() : null;
        ActivityEvent.EventType eventType = switch (request.getMethod()) {
            case "POST" -> ActivityEvent.EventType.CREATE;
            case "PUT", "PATCH" -> ActivityEvent.EventType.UPDATE;
            default -> ActivityEvent.EventType.READ;
        };
        // Prefere o ID informado pela exceção e usa o parâmetro da rota como alternativa.
        String activityId = exception instanceof DependencyUnavailableException unavailable
                ? unavailable.getActivityId() : null;
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (activityId == null && variables instanceof Map<?, ?> map && map.get("id") instanceof String id) {
            activityId = id;
        }

        // Cria um identificador compartilhado pelo log e pelo evento enviado ao tópico de auditoria.
        String logId = String.valueOf(io.hypersistence.tsid.TSID.fast().toLong());
        ActivityLog errorLog = ActivityLog.builder()
                .id(logId).activityId(activityId).eventType(eventType.name()).userId(userId)
                .route(AuditRoute.fromRequest(request)).timestamp(Instant.now())
                .statusCode(statusCode).status("ERROR").errorMessage("Falha na operação").build();
        ActivityEvent event = ActivityEvent.builder()
                .id(logId).eventType(eventType).userId(userId).payload(errorLog).build();
        activityProducer.publishActivity(KafkaConfigEnum.LOGS, mapper.writeValueAsString(event));
    }
}
