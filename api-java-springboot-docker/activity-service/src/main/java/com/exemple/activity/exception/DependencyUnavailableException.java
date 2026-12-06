package com.exemple.activity.exception;

/** Indica a indisponibilidade de uma dependência e pode identificar a atividade afetada. */
public class DependencyUnavailableException extends IllegalStateException {
    private final String activityId;

    /** Cria a exceção com mensagem e causa, sem associá-la a uma atividade. */
    public DependencyUnavailableException(String message, Throwable cause) {
        this(message, cause, null);
    }

    /** Cria a exceção com mensagem, causa e identificador opcional da atividade. */
    public DependencyUnavailableException(String message, Throwable cause, String activityId) {
        super(message, cause);
        this.activityId = activityId;
    }

    /** Retorna o identificador da atividade afetada, ou null quando não informado. */
    public String getActivityId() {
        return activityId;
    }
}
