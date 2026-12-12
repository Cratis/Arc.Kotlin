// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.switching.AvailabilityOverridePermission;
import io.cratis.arc.switching.SwitchingOptions;
import java.util.ArrayList;
import java.util.List;

/**
 * What a caller may switch outside Development: tenants, rehearsals, and availability overrides. Everything is off by
 * default. Bound from {@code cratis.arc.switching}.
 */
public final class ArcSwitchingProperties {
    private boolean allowTenantSwitching;
    private boolean allowRehearsalSwitching;
    private List<String> rehearsalRoles = new ArrayList<>();
    private AvailabilityOverridePermission overridePermission = AvailabilityOverridePermission.None;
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

    /** Gets the roles that may select a rehearsal; any authenticated caller when empty. */
    public List<String> getRehearsalRoles() {
        return rehearsalRoles;
    }

    /** Sets the roles that may select a rehearsal; any authenticated caller when empty. */
    public void setRehearsalRoles(List<String> value) {
        if (value == null) throw new IllegalArgumentException("rehearsalRoles cannot be null.");
        rehearsalRoles = new ArrayList<>(value);
    }

    /** Gets how far a caller in the override roles may override availability. */
    public AvailabilityOverridePermission getOverridePermission() {
        return overridePermission;
    }

    /** Sets how far a caller in the override roles may override availability: none, narrow or widen. */
    public void setOverridePermission(AvailabilityOverridePermission value) {
        if (value == null) throw new IllegalArgumentException("overridePermission cannot be null; use none, narrow or widen.");
        overridePermission = value;
    }

    /** Gets the roles that get the override permission; any authenticated caller when empty. */
    public List<String> getOverrideRoles() {
        return overrideRoles;
    }

    /** Sets the roles that get the override permission; any authenticated caller when empty. */
    public void setOverrideRoles(List<String> value) {
        if (value == null) throw new IllegalArgumentException("overrideRoles cannot be null.");
        overrideRoles = new ArrayList<>(value);
    }

    /** The switching options these properties describe. */
    public SwitchingOptions toOptions() {
        return new SwitchingOptions(
            allowTenantSwitching,
            allowRehearsalSwitching,
            List.copyOf(rehearsalRoles),
            overridePermission,
            List.copyOf(overrideRoles));
    }
}
