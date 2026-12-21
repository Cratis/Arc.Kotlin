// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.samples.javaspringboot.conformance;

import io.cratis.arc.queries.ObservableState;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/** Holds the live conformance revision and counts the subscriptions that observe it. */
@Component
public final class ConformanceLiveSource {
    private final ConformanceLedger ledger;
    private final ObservableState<List<ConformanceLiveView>> state =
        new ObservableState<>(List.of(new ConformanceLiveView("live", 0)));

    /**
     * Initializes a new instance of the {@link ConformanceLiveSource} class.
     *
     * @param ledger The ledger whose gauge counts active subscriptions.
     */
    public ConformanceLiveSource(ConformanceLedger ledger) {
        this.ledger = ledger;
    }

    /**
     * Observes the revision; the ledger gauge is up while a subscription is active.
     *
     * @return A counting publisher of the row.
     */
    public Flow.Publisher<List<ConformanceLiveView>> observe() {
        return subscriber -> {
            ledger.liveOpened();
            var closed = new AtomicBoolean();
            Runnable close = () -> {
                if (closed.compareAndSet(false, true)) {
                    ledger.liveClosed();
                }
            };
            state.subscribe(new Flow.Subscriber<List<ConformanceLiveView>>() {
                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    subscriber.onSubscribe(new Flow.Subscription() {
                        @Override
                        public void request(long n) {
                            subscription.request(n);
                        }

                        @Override
                        public void cancel() {
                            close.run();
                            subscription.cancel();
                        }
                    });
                }

                @Override
                public void onNext(List<ConformanceLiveView> item) {
                    subscriber.onNext(item);
                }

                @Override
                public void onError(Throwable throwable) {
                    close.run();
                    subscriber.onError(throwable);
                }

                @Override
                public void onComplete() {
                    close.run();
                    subscriber.onComplete();
                }
            });
        };
    }

    /**
     * Sets the revision and pushes it to every subscriber.
     *
     * @param revision The revision to publish.
     */
    public synchronized void set(int revision) {
        state.set(List.of(new ConformanceLiveView("live", revision)));
    }
}
