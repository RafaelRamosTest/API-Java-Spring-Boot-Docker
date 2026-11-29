package com.exemple.activity.dto;

import java.util.List;

public record ActivityListResponse(int totalActivities, List<ActivityResponseInternal> activities) {

    public ActivityListResponse(List<ActivityResponseInternal> activities) {
        this(activities.size(), activities);
    }
}
