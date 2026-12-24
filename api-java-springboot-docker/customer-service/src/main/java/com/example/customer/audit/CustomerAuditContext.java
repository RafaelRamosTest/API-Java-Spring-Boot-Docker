package com.example.customer.audit;

/** Centraliza as chaves de atributos HTTP compartilhadas entre autenticação, controller e auditoria. */
public final class CustomerAuditContext {
    public static final String USER_ID = CustomerAuditContext.class.getName() + ".userId";
    public static final String OPERATION_ID = CustomerAuditContext.class.getName() + ".operationId";

    /** Impede instanciar uma classe que contém apenas constantes. */
    private CustomerAuditContext() {}
}
