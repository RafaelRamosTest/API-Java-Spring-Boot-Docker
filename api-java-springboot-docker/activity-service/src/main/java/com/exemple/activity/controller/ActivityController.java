
package com.exemple.activity.controller;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityListResponse;
import com.exemple.activity.dto.ActivityOperationResponse;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityResponseInternal;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.service.ActivityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/**
 * Expõe os endpoints de atividades. A segurança das rotas é aplicada pela
 * configuração do Spring Security; o subject do JWT identifica o usuário.
 */
@RestController
@RequestMapping("/activities")
@Tag(name = "Atividades", description = "Consultas e operações de atividades")
@SecurityRequirement(name = "bearerAuth")
public class ActivityController {

    private final ActivityService activityService;

    /**
     * Recebe o serviço que executa as operações de atividades.
     * @param activityService serviço de atividades
     */
    public ActivityController(ActivityService activityService) {
        this.activityService = activityService;
    }

    /**
     * Lista atividades obtidas da fonte externa e registra a consulta.
     * @param jwt token autenticado, de cujo subject é extraído o usuário
     * @param request requisição usada para identificar a rota de auditoria
     * @return atividades no formato externo
     */
    @Operation(summary = "Consultar atividades externas",
            description = "Consulta a API externa sem cache, sujeita ao Circuit Breaker.")
    @GetMapping
    public List<ActivityResponseExternal> getActivities(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        // Normaliza a rota para que a auditoria registre o endpoint, não dados da requisição.
        String route = AuditRoute.fromRequest(request);
        // O serviço consulta a API externa e registra a auditoria da leitura.
        return activityService.listAllActivitiesExternal(userId, route);
    }

    /**
     * Lista uma página das atividades internas pertencentes ao usuário.
     * @param jwt token autenticado
     * @param request requisição usada para identificar a rota de auditoria
     * @param page índice da página, começando em zero
     * @return atividades e informações de paginação
     * @throws ServletRequestBindingException se a página for negativa
     */
    @Operation(summary = "Listar atividades internas",
            description = "Retorna até 10 atividades por página; a primeira página é 0.")
    @GetMapping("/all")
    public ActivityListResponse getAllActivities(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page) throws ServletRequestBindingException {
        // O índice começa em zero; uma página negativa é uma requisição inválida.
        if (page < 0) {
            throw new ServletRequestBindingException("page must not be negative");
        }
        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        // O serviço consulta apenas atividades do usuário e retorna os metadados da página.
        return activityService.listAllActivitiesInternal(userId, route, page);
    }

    /**
     * Busca uma atividade interna pelo ID e pelo usuário autenticado.
     * @param id identificador da atividade
     * @param jwt token autenticado
     * @param request requisição usada para identificar a rota de auditoria
     * @return atividade encontrada
     */
    @Operation(summary = "Consultar atividade por ID")
    @GetMapping("/{id}")
    public ActivityResponseInternal getActivityById(
            @PathVariable String id,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        // O subject identifica o proprietário a ser usado na consulta por ID.
        String userId = jwt.getSubject();
        String route = AuditRoute.fromRequest(request);
        return activityService.getActivityById(id, userId, route);
    }

    /**
     * Valida a solicitação e encaminha a criação assíncrona da atividade.
     * @param activity dados de criação; o ID é gerado pelo servidor
     * @param jwt token autenticado
     * @param request requisição usada para identificar a rota de auditoria
     * @return ID gerado e mensagem de operação em andamento
     */
    @Operation(summary = "Criar atividade",
            description = "Confirma a publicação no Kafka; a persistência ocorre de forma assíncrona.")
    @ApiResponse(responseCode = "409", description = "Título já existente em uma atividade persistida")
    @PostMapping("/create")
    public ActivityOperationResponse createActivity(
            @Valid @RequestBody ActivityCreateRequest activity,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {

        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        // Após a validação do corpo pelo Spring, o serviço publica a criação no Kafka.
        ActivityCreateRequest createdActivity = activityService.createActivity(activity, userId, route);
        // A resposta confirma a aceitação do evento, não a persistência assíncrona.
        return new ActivityOperationResponse(
                createdActivity.id(),
                "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar"
        );
    }

    /**
     * Valida a solicitação e encaminha a atualização assíncrona de uma atividade do usuário.
     * @param id identificador da atividade
     * @param activity dados da atualização
     * @param jwt token autenticado
     * @param request requisição usada para identificar a rota de auditoria
     * @return ID e mensagem de operação em andamento
     */
    @Operation(summary = "Atualizar atividade",
            description = "Confirma a publicação no Kafka; a persistência ocorre de forma assíncrona.")
    @ApiResponse(responseCode = "409", description = "Título já existente em uma atividade persistida")
    @PutMapping("/update/{id}")
    public ActivityOperationResponse updateActivity(
            @PathVariable String id,
            @Valid @RequestBody ActivityUpdateRequest activity,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {

        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        // O serviço verifica o proprietário e publica o evento para processamento assíncrono.
        activityService.updateActivity(id, activity, userId, route);
        // A mensagem informa que a operação está em andamento.
        return new ActivityOperationResponse(
                id,
                "Atualização em andamento. Em alguns instantes será concluído e poderá consultar"
        );
    }
}