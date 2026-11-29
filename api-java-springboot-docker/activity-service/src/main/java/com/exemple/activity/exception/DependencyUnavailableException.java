package com.exemple.activity.exception;

public class DependencyUnavailableException extends IllegalStateException {
    private final String activityId;

    public DependencyUnavailableException(String message, Throwable cause) {
        this(message, cause, null);
    }

    public DependencyUnavailableException(String message, Throwable cause, String activityId) {
        super(message, cause);
        this.activityId = activityId;
    }

    public String getActivityId() {
        return activityId;
    }
}
