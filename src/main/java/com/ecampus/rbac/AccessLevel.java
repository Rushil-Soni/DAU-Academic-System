package com.ecampus.rbac;

public enum AccessLevel {
    NONE,
    VIEW,
    EDIT;

    public boolean canView() {
        return this == VIEW || this == EDIT;
    }

    public boolean canEdit() {
        return this == EDIT;
    }
}
