package com.example.customer.audit;

public final class CustomerAuditContext {
    public static final String USER_ID = CustomerAuditContext.class.getName() + ".userId";
    public static final String OPERATION_ID = CustomerAuditContext.class.getName() + ".operationId";

    private CustomerAuditContext() {}
}
