// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.switching.AvailabilityOverridePermission;
import io.cratis.arc.switching.SwitchingOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a caller may switch outside Development: tenants and rehearsals. Everything is off by default. Who may select a
 * rehearsal, and override availability inside it, is declared on the rehearsal. Bound from {@code cratis.arc.switching}.
 */
public final class ArcSwitchingProperties {
    private boolean allowTenantSwitching;
    private boolean allowRehearsalSwitching;
    private List<String> rehearsalRoles = new ArrayList<>();
    private String overridePermission;
    private List<String> overrideRoles = new ArrayList<>();

    /** Gets whether a caller may select another tenant than its own. */
    public boolean isAllowTenantSwitching() {
        return allowTenantSwitching;
    }

    /** Sets whether a caller may select another tenant than its own. */
    public void setAllowTenantSwitching(boolean value) {
        allowTenantSwitching = value;
    }

    /** Gets whether a caller may select a rehearsal; the application lock for rehearsal selection. */
    public boolean isAllowRehearsalSwitching() {
        return allowRehearsalSwitching;
    }

    /** Sets whether a caller may select a rehearsal; the application lock for rehearsal selection. */
    public void setAllowRehearsalSwitching(boolean value) {
        allowRehearsalSwitching = value;
    }

    /**
     * Gets the roles of which, outside Development, a caller must also hold one to select a rehearsal its gates allow.
     * @deprecated Declare who may select a rehearsal on the rehearsal (availability/authorize).
     */
    @Deprecated
    public List<String> getRehearsalRoles() {
        return rehearsalRoles;
    }

    /**
     * Sets the rehearsal roles; a comma-separated value is split by the binding. {@code null} means not set.
     * Entries are trimmed and blanks dropped when resolving roles. The reserved names {@code *} and {@code **} are not allowed.
     * @deprecated Declare who may select a rehearsal on the rehearsal (availability/authorize).
     */
    @Deprecated
    public void setRehearsalRoles(List<String> value) {
        if (value != null) {
            ConfiguredRoleNames.rejectReserved("cratis.arc.switching.rehearsal-roles", value);
        }
        rehearsalRoles = value == null ? new ArrayList<>() : new ArrayList<>(value);
    }

    /**
     * Gets the override permission as configured. It grants nothing and is reported at startup when not {@code none}.
     * @deprecated Declare overrides on the rehearsal.
     */
    @Deprecated
    public String getOverridePermission() {
        return overridePermission;
    }

    /**
     * Sets the override permission. It grants nothing; {@code null} means not set.
     * @deprecated Declare overrides on the rehearsal.
     */
    @Deprecated
    public void setOverridePermission(String value) {
        overridePermission = value;
    }

    /**
     * Gets the override roles. They grant nothing and are reported at startup when one is set.
     * @deprecated Declare overrides on the rehearsal.
     */
    @Deprecated
    public List<String> getOverrideRoles() {
        return overrideRoles;
    }

    /**
     * Sets the override roles. They grant nothing; {@code null} means not set.
     * @deprecated Declare overrides on the rehearsal.
     */
    @Deprecated
    public void setOverrideRoles(List<String> value) {
        overrideRoles = value == null ? new ArrayList<>() : new ArrayList<>(value);
    }

    /** Whether the configured override permission is set but is not one of none, narrow or widen. */
    boolean isOverridePermissionUnreadable() {
        return overridePermission != null && parsedOverridePermission() == null;
    }

    private AvailabilityOverridePermission parsedOverridePermission() {
        return overridePermission == null ? null
            : AvailabilityOverridePermission.fromWire(overridePermission.trim().toLowerCase(Locale.ROOT));
    }

    /** The switching options these properties describe. */
    @SuppressWarnings("deprecation")
    public SwitchingOptions toOptions() {
        AvailabilityOverridePermission permission = parsedOverridePermission();
        return new SwitchingOptions(
            allowTenantSwitching,
            allowRehearsalSwitching,
            List.copyOf(rehearsalRoles),
            permission == null ? AvailabilityOverridePermission.None : permission,
            List.copyOf(overrideRoles));
    }
}
