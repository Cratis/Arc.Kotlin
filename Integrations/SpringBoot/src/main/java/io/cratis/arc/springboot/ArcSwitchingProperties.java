// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.springboot;

import io.cratis.arc.switching.SwitchingOptions;

/**
 * What a caller may switch outside Development: tenants and rehearsals. Everything is off by default. Who may select a
 * rehearsal, and override availability inside it, is declared on the rehearsal. Bound from {@code cratis.arc.switching}.
 */
public final class ArcSwitchingProperties {
    private boolean allowTenantSwitching;
    private boolean allowRehearsalSwitching;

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

    /** The switching options these properties describe. */
    public SwitchingOptions toOptions() {
        return new SwitchingOptions(allowTenantSwitching, allowRehearsalSwitching);
    }
}
