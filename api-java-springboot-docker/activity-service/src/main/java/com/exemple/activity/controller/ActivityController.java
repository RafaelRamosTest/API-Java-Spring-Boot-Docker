
package com.exemple.activity.controller;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityListResponse;
import com.exemple.activity.dto.ActivityOperationResponse;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityResponseInternal;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.service.ActivityService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/activities")
//@PreAuthorize("isAuthenticated()")
public class ActivityController {

    private final ActivityService activityService;

    public ActivityController(ActivityService activityService) {
        this.activityService = activityService;
    }

    @GetMapping
    public List<ActivityResponseExternal> getActivities(
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        return activityService.listAllActivitiesExternal(userId, route);
    }

    @GetMapping("/all")
    public ActivityListResponse getAllActivities(
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page) throws ServletRequestBindingException {
        if (page < 0) {
            throw new ServletRequestBindingException("page must not be negative");
        }
        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        return activityService.listAllActivitiesInternal(userId, route, page);
    }

    @GetMapping("/{id}")
    public ActivityResponseInternal getActivityById(
            @PathVariable String id,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {
        String userId = jwt.getSubject();
        String route = AuditRoute.fromRequest(request);
        return activityService.getActivityById(id, userId, route);
    }

    @PostMapping("/create")
    public ActivityOperationResponse createActivity(
            @Valid @RequestBody ActivityCreateRequest activity,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {

        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        ActivityCreateRequest createdActivity = activityService.createActivity(activity, userId, route);
        return new ActivityOperationResponse(
                createdActivity.id(),
                "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar"
        );
    }

    @PutMapping("/update/{id}")
    public ActivityOperationResponse updateActivity(
            @PathVariable String id,
            @Valid @RequestBody ActivityUpdateRequest activity,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) {

        String userId = jwt.getSubject(); // Captura o ID do usuário logado
        String route = AuditRoute.fromRequest(request);
        activityService.updateActivity(id, activity, userId, route);
        return new ActivityOperationResponse(
                id,
                "Atualização em andamento. Em alguns instantes será concluído e poderá consultar"
        );
    }
}