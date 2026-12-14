// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.chronicle;

import io.cratis.arc.auditing.AuditAction;
import io.cratis.arc.auditing.AuditRecord;
import io.cratis.arc.chronicle.auditing.ChronicleAudit;
import io.cratis.arc.chronicle.auditing.RehearsalSelectionRefused;
import io.cratis.arc.commands.ConcurrentCommandHandlerRegistry;
import io.cratis.arc.rehearsals.RehearsalBuilder;
import io.cratis.arc.rehearsals.RehearsalCoroutineContext;
import io.cratis.arc.rehearsals.RehearsalName;
import io.cratis.arc.rehearsals.Rehearsals;
import io.cratis.chronicle.ChronicleOptions;
import io.cratis.chronicle.observation.IObserverDeliveryScope;
import io.cratis.chronicle.observation.ObserverDeliveryContext;
import io.cratis.chronicle.observation.ObserverDeliveryKind;
import java.util.List;
import kotlin.coroutines.CoroutineContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class ChronicleRehearsalsJavaConformanceTest {
    @Test
    void rehearsalsAndAuditAreJavaFriendly() {
        ChronicleRehearsals rehearsals = new ChronicleRehearsals(Rehearsals.of(RehearsalBuilder.rehearsal("Staging").build()));
        assertNotNull(new RehearsalReactors(rehearsals));
        assertNotNull(new ChronicleCommandResponseValueHandler(tenant -> null, new ConcurrentCommandHandlerRegistry(), null, rehearsals));

        assertEquals("tenant~staging", ChronicleRehearsals.namespaceOf("tenant", RehearsalName.of("Staging")));
        assertEquals("tenant", ChronicleRehearsals.productionOf("tenant~staging"));
        assertEquals("staging", ChronicleRehearsals.rehearsalOfNamespace("tenant~staging"));
        assertNull(ChronicleRehearsals.rehearsalOfNamespace("tenant"));

        assertEquals("Staging", rehearsals.contextOfNamespace("tenant~staging").getName().value());
        assertNull(rehearsals.contextOfNamespace("tenant").getName());
        IObserverDeliveryScope scope = new RehearsalObserverDeliveryScope(rehearsals);
        CoroutineContext delivered = scope.enter(new ObserverDeliveryContext("store", "tenant~staging", "Notify", ObserverDeliveryKind.REACTOR, Object.class));
        assertEquals("Staging", delivered.get(RehearsalCoroutineContext.Key).getRehearsal().getName().value());
        assertEquals(1, ChronicleOptions.fromConnectionString("chronicle://localhost:35000").withObserverDeliveryScopes(List.of(scope)).getObserverDeliveryScopes().size());

        Object event = ChronicleAudit.toEvent(new AuditRecord(AuditAction.RehearsalSelectionRefused, "ada", "tenant", "Staging", null, "forbidden"));
        assertEquals(new RehearsalSelectionRefused("tenant", "Staging", "", "forbidden"), event);
    }
}
