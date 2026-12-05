package com.exemple.activity.dto;

import java.util.List;

public record ActivityListResponse(int totalActivities, List<ActivityResponseInternal> activities,
                                   int page, int size, int totalPages, long totalElements) {}
