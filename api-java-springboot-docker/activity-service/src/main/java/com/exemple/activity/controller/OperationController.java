package com.exemple.activity.controller;

import com.exemple.activity.model.ActivityOperation;
import com.exemple.activity.service.OperationTrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;

@RestController
@RequestMapping("/operations")
@SecurityRequirement(name = "bearerAuth")
public class OperationController {
    private final OperationTrackingService tracking;
    public OperationController(OperationTrackingService tracking) { this.tracking = tracking; }

    public record OperationResponse(String operationId, String activityId, String type,
                                    ActivityOperation.Status status, Instant createdAt, Instant updatedAt) {}

    @GetMapping("/{operationId}")
    @Operation(summary = "Consultar operação própria",
            description = "PENDING e UNCERTAIN exigem reconciliação manual; não provam ausência de efeitos. " +
                    "PROCESSING_FAILED indica tentativas esgotadas e envio confirmado à DLT, " +
                    "sem garantir ausência de efeitos; reprocessamento pode resultar em COMPLETED. " +
                    "COMPLETED confirma a persistência observada pelo consumidor.")
    public OperationResponse get(@PathVariable String operationId,
                                 @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        ActivityOperation op = tracking.find(operationId, jwt.getSubject());
        return new OperationResponse(op.operationId(), op.activityId(), op.type(), op.status(),
                op.createdAt(), op.updatedAt());
    }
}
