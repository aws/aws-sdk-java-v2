/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.utils.cache;

import static java.time.temporal.ChronoUnit.MINUTES;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.utils.ComparableUtils;
import software.amazon.awssdk.utils.LogSanitizer;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.SdkAutoCloseable;
import software.amazon.awssdk.utils.Validate;

/**
 * A wrapper for a {@link Supplier} that applies certain caching rules to the retrieval of its value, including customizable
 * pre-fetching behaviors for updating values as they get close to expiring so that not all threads have to block to update the
 * value.
 *
 * For example, the {@link OneCallerBlocks} strategy will have a single caller block to update the value, and the
 * {@link NonBlocking} strategy maintains a thread pool for updating the value asynchronously in the background.
 *
 * This should be created using {@link #builder(Supplier)}.
 */
@SdkProtectedApi
public class CachedSupplier<T> implements Supplier<T>, SdkAutoCloseable {
    private static final Logger log = Logger.loggerFor(CachedSupplier.class);

    /**
     * Maximum time to wait for a blocking refresh lock before calling refresh again. This is to rate limit how many times we call
     * refresh. In the ideal case, refresh always occurs in a timely fashion and only one thread actually does the refresh.
     *
     * <p>Not used in {@link StaleValueBehavior#ALLOW} mode; see {@link #acquireRefreshLock(boolean, boolean)}.
     */
    private static final Duration BLOCKING_REFRESH_MAX_WAIT = Duration.ofSeconds(5);

    /**
     * The lower end of the refresh backoff range (inclusive), for every remaining lifetime.
     */
    private static final long BACKOFF_MIN_SECONDS = 60;

    /**
     * Smallest value of the upper end of the refresh backoff range (inclusive), used when half the cached value's remaining
     * lifetime is less than this, including when it has expired. It keeps the backoff jittered near and after expiration.
     */
    private static final long BACKOFF_UPPER_BOUND_FLOOR_SECONDS = 90;

    /**
     * Largest value of the upper end of the refresh backoff range (inclusive), used when half the cached value's remaining
     * lifetime is more than this.
     */
    private static final long BACKOFF_UPPER_BOUND_CAP_SECONDS = 600;

    /**
     * Minimum cache duration for a non-recoverable error (inclusive).
     */
    private static final int NON_RECOVERABLE_ERROR_CACHE_MIN_SECONDS = 1;

    /**
     * Maximum cache duration for a non-recoverable error (inclusive).
     */
    private static final int NON_RECOVERABLE_ERROR_CACHE_MAX_SECONDS = 5;


    /**
     * Used as a primitive form of rate limiting for the speed of our refreshes. This will make sure that the backing supplier has
     * a period of time to update the value when the {@link RefreshResult#staleTime()} arrives without getting called by every
     * thread that initiates a {@link #get()}.
     */
    private final Lock refreshLock = new ReentrantLock();

    /**
     * The strategy we should use for pre-fetching the cached data when the {@link RefreshResult#prefetchTime()} arrives. This is
     * configured when the cache is created via {@link Builder#prefetchStrategy(PrefetchStrategy)}.
     */
    private final PrefetchStrategy prefetchStrategy;

    /**
     * Whether the {@link #prefetchStrategy} has been initialized via {@link PrefetchStrategy#initializeCachedSupplier}.
     */
    private final AtomicBoolean prefetchStrategyInitialized = new AtomicBoolean(false);

    /**
     * How the supplier should behave when the cached value is stale on retrieval or fails to be retrieved.
     */
    private final StaleValueBehavior staleValueBehavior;

    /**
     * The clock used by this supplier. Adjustable for testing.
     */
    private final Clock clock;

    /**
     * The name to include with each log message, to differentiate caches.
     */
    private final String cachedValueName;

    /**
     * The value currently stored in this cache.
     */
    private volatile RefreshResult<T> cachedValue;

    /**
     * The "expensive" to call supplier that is used to refresh the {@link #cachedValue}.
     */
    private final Supplier<RefreshResult<T>> valueSupplier;

    /**
     * Random instance used for jittering refresh results.
     */
    private final Random jitterRandom = new Random();

    /**
     * Predicate that determines whether an exception represents a non-recoverable refresh failure
     * that should bypass static stability (i.e., be re-thrown immediately without applying the refresh backoff).
     */
    private final Predicate<RuntimeException> nonRecoverableErrorPredicate;

    /**
     * Predicate that determines whether an exception represents a refresh failure that is non-recoverable only when no
     * unexpired value is cached. See {@link Builder#nonRecoverableWhenExpiredErrorPredicate(Predicate)}.
     */
    private final Predicate<RuntimeException> nonRecoverableWhenExpiredErrorPredicate;

    /**
     * Tracks when the next refresh attempt is allowed after a failure. This is set under {@link #refreshLock}
     * and read without the lock (volatile). When non-null and in the future, {@link #get()} returns the cached
     * value without contacting the source.
     *
     * <p>{@code invalidate()} never clears this field. It only shortens a backoff that has more than 90 seconds left.
     */
    private volatile Instant nextAllowedRefreshTime;

    /**
     * The most recent non-recoverable error returned by the credential source. While {@link #cachedNonRecoverableErrorExpiresAt}
     * is in the future, subsequent refresh attempts re-raise this error without contacting the source. This protects the
     * credential source from callers that catch and retry in a tight loop.
     *
     * <p>Set under {@link #refreshLock}. Cleared on successful refresh.
     */
    private volatile RuntimeException cachedNonRecoverableError;

    /**
     * The expiration time for {@link #cachedNonRecoverableError}. After this instant, the next refresh attempt will contact
     * the credential source again instead of re-raising the cached error.
     *
     * <p>Set under {@link #refreshLock}. Cleared on successful refresh.
     */
    private volatile Instant cachedNonRecoverableErrorExpiresAt;

    /**
     * Predicates passed to {@link #invalidate(Predicate)} that matched the cached value, so they match the values a service
     * rejected. In {@link StaleValueBehavior#ALLOW} mode, a refresh that returns a value one of them matches is a failed
     * refresh. Some sources, such as IMDS, keep returning the same value until it rotates. If that refresh succeeded, it
     * would clear the refresh backoff, and every rejection would cause another call to the source.
     *
     * <p>Only recorded in {@link StaleValueBehavior#ALLOW} mode. Cleared when a refresh succeeds.
     */
    private final List<Predicate<T>> rejectedValuePredicates = new CopyOnWriteArrayList<>();

    /**
     * Whether the cached value had an expiration when it was fetched (see {@link #hasExpiration(RefreshResult)}).
     * {@link #invalidate(Predicate)} gives the cached value an expiration, so this records the value as the source returned
     * it. In {@link StaleValueBehavior#ALLOW} mode, a refresh that returns a value without an expiration is a failed refresh
     * when this is {@code true}. A value fetched without an expiration keeps being refreshed as before.
     *
     * <p>Set under {@link #refreshLock} when a fetched value is cached.
     */
    private volatile boolean cachedValueHasExpiration;

    private CachedSupplier(Builder<T> builder) {
        Validate.notNull(builder.supplier, "builder.supplier");
        Validate.notNull(builder.prefetchJitterEnabled, "builder.prefetchJitterEnabled");

        this.valueSupplier = jitteredPrefetchValueSupplier(nullStaleTimeAsNeverStaleValueSupplier(builder.supplier),
                                                           builder.prefetchJitterEnabled);
        this.prefetchStrategy = Validate.notNull(builder.prefetchStrategy, "builder.prefetchStrategy");
        this.staleValueBehavior = Validate.notNull(builder.staleValueBehavior, "builder.staleValueBehavior");
        this.clock = Validate.notNull(builder.clock, "builder.clock");
        this.cachedValueName = Validate.notNull(builder.cachedValueName, "builder.cachedValueName");
        this.nonRecoverableErrorPredicate = builder.nonRecoverableErrorPredicate;
        this.nonRecoverableWhenExpiredErrorPredicate = builder.nonRecoverableWhenExpiredErrorPredicate;
    }

    /**
     * Retrieve a builder that can be used for creating a {@link CachedSupplier}.
     *
     * @param valueSupplier The value supplier that should have its value cached.
     */
    public static <T> CachedSupplier.Builder<T> builder(Supplier<RefreshResult<T>> valueSupplier) {
        return new CachedSupplier.Builder<>(valueSupplier);
    }

    @Override
    public T get() {
        if (cacheIsStale()) {
            if (refreshRateLimited()) {
                return this.cachedValue.value();
            }
            log.debug(() -> "(" + cachedValueName + ") Cached value is stale and will be refreshed.");
            refreshCache(true);
        } else if (shouldInitiateCachePrefetch()) {
            if (refreshRateLimited()) {
                return this.cachedValue.value();
            }
            if (this.cachedNonRecoverableError != null) {
                // The last refresh failed with a non-recoverable error. Refresh on this caller's thread, so that the error
                // reaches the caller even if the prefetch strategy refreshes in the background.
                log.debug(() -> "(" + cachedValueName + ") Cached value has reached prefetch time and the last refresh "
                               + "failed with a non-recoverable error. Refreshing on the calling thread.");
                refreshCache(false);
            } else {
                log.debug(() -> "(" + cachedValueName + ") Cached value has reached prefetch time and will be refreshed.");
                prefetchCache();
            }
        }

        return this.cachedValue.value();
    }

    /**
     * Marks the cached value for mandatory refresh if the predicate matches.
     * Sets staleTime to now() so the next get() triggers a refresh, subject to
     * the refresh backoff gate ({@code nextAllowedRefreshTime}). Also sets the cached value's
     * {@link RefreshResult#expiration()} to now, so that if the refresh fails, the refresh backoff treats the
     * invalidated value as expired.
     *
     * <p>In {@link StaleValueBehavior#ALLOW} mode, the predicate is also kept until a refresh succeeds, and a refresh that
     * returns a value the predicate matches is a failed refresh: the cached value is kept and the refresh backoff applies.
     * The predicate should therefore match on a stable identifier of the value, such as the access key ID of credentials,
     * rather than on the instance.
     *
     * <p>This method MUST NOT discard the cached value, and MUST NOT clear or bypass the refresh backoff. If more than 90
     * seconds of the backoff remain, it shortens the backoff to the one for an expired value, 60 to 90 seconds from now.
     *
     * <p>If there is no cached value, this method is a no-op — the predicate will not be called.
     *
     * <p>If the lock is not immediately available, because a refresh or another invalidation is in progress, this method
     * does not wait for it. In {@link StaleValueBehavior#ALLOW} mode, if the predicate matches the cached value, it records
     * the predicate without invalidating the cached value, so that the refresh holding the lock checks the value it fetched
     * against it. If that refresh fails, the cached value is invalidated before the refresh backoff is applied. A rejection
     * recorded after the refresh has checked the fetched value has no effect on that refresh.
     *
     * @param matchesCachedValue A predicate that returns true if the cached value
     *                           is the one that should be invalidated. The value passed
     *                           to the predicate is guaranteed to be non-null.
     */
    public void invalidate(Predicate<T> matchesCachedValue) {
        if (!refreshLock.tryLock()) {
            recordRejectedValueWithoutLock(matchesCachedValue);
            return;
        }
        try {
            RefreshResult<T> currentCachedValue = this.cachedValue;
            if (currentCachedValue == null || currentCachedValue.value() == null) {
                return;
            }
            if (!matchesCachedValue.test(currentCachedValue.value())) {
                return;
            }
            // Set staleTime = now, routing next get() through mandatory refresh
            // (subject to nextAllowedRefreshTime gate). Set expiration = now so a failed refresh of the
            // invalidated value uses the refresh backoff for expired values.
            Instant now = clock.instant();
            RefreshResult<T> invalidatedValue = expiredAt(currentCachedValue, now);
            this.cachedValue = invalidatedValue;
            if (staleValueBehavior == StaleValueBehavior.ALLOW) {
                recordRejectedValue(matchesCachedValue, currentCachedValue.value());
            }
            shortenRefreshBackoff(invalidatedValue, now);
            log.debug(() -> "(" + cachedValueName + ") Cached value invalidated. "
                           + "Next get() will attempt mandatory refresh.");
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * Shortens a refresh backoff that has more than {@link #BACKOFF_UPPER_BOUND_FLOOR_SECONDS} left when the cached value is
     * invalidated. A backoff applied while the value had lifetime left can last up to
     * {@link #BACKOFF_UPPER_BOUND_CAP_SECONDS}. It is redrawn for the invalidated value, which has no remaining lifetime, so it
     * ends 60 to 90 seconds from now. This limits how long the rejected value is used, and never lengthens the backoff.
     */
    private void shortenRefreshBackoff(RefreshResult<T> invalidatedValue, Instant now) {
        Instant nextAllowed = this.nextAllowedRefreshTime;
        if (nextAllowed == null || !nextAllowed.isAfter(now.plusSeconds(BACKOFF_UPPER_BOUND_FLOOR_SECONDS))) {
            return;
        }
        long backoffSeconds = refreshBackoffSeconds(invalidatedValue, now);
        this.nextAllowedRefreshTime = now.plusSeconds(backoffSeconds);
        log.debug(() -> "(" + cachedValueName + ") Shortened the refresh backoff for the invalidated value. A refresh will be "
                       + "attempted again after " + backoffSeconds + " seconds.");
    }

    /**
     * Returns a copy of the given value that is stale and expired at {@code now}, so that the next {@link #get()} refreshes it
     * and a failed refresh applies the refresh backoff for expired values.
     */
    private static <T> RefreshResult<T> expiredAt(RefreshResult<T> value, Instant now) {
        return value.toBuilder()
                    .staleTime(now)
                    .prefetchTime(now)
                    .expiration(now)
                    .build();
    }

    /**
     * Records a rejection that arrived while another thread holds the {@link #refreshLock}, so that the refresh holding the
     * lock treats a fetched value the predicate matches as a failed refresh. Nothing is recorded if the cached value does
     * not match the predicate: a refresh has already replaced the rejected value, so the rejection no longer applies.
     */
    private void recordRejectedValueWithoutLock(Predicate<T> matchesCachedValue) {
        if (staleValueBehavior != StaleValueBehavior.ALLOW) {
            log.debug(() -> "(" + cachedValueName + ") Refresh lock held by another thread during invalidation; "
                           + "skipping because either a refresh or another invalidation is already in progress.");
            return;
        }
        RefreshResult<T> currentCachedValue = this.cachedValue;
        if (currentCachedValue == null || currentCachedValue.value() == null
            || !matchesCachedValue.test(currentCachedValue.value())) {
            return;
        }
        recordRejectedValue(matchesCachedValue, currentCachedValue.value());
        log.debug(() -> "(" + cachedValueName + ") Refresh lock held by another thread during invalidation. Recorded the "
                       + "rejection, so that the in-progress refresh fails if it returns the rejected value.");
    }

    /**
     * Returns the given cached value invalidated (see {@link #expiredAt(RefreshResult, Instant)}) if a service rejected it and
     * it has not already expired, or the given value otherwise. Called before the refresh backoff is applied after a failed
     * refresh, so that a rejection recorded while the refresh held the {@link #refreshLock} takes effect, and the backoff is
     * the one for expired values.
     */
    private RefreshResult<T> expireIfRejected(RefreshResult<T> cachedValue, Instant now) {
        if (!isRejected(cachedValue.value()) || isExpired(cachedValue, now)) {
            return cachedValue;
        }
        log.debug(() -> "(" + cachedValueName + ") Cached value was rejected while the failed refresh was in progress. "
                       + "Invalidating it.");
        return expiredAt(cachedValue, now);
    }

    /**
     * Records a predicate that matches a value a service rejected, unless a predicate that matches the same cached value is
     * already recorded.
     */
    private void recordRejectedValue(Predicate<T> matchesRejectedValue, T rejectedValue) {
        if (!isRejected(rejectedValue)) {
            rejectedValuePredicates.add(matchesRejectedValue);
        }
    }

    /**
     * Returns {@code true} if a recorded predicate from {@link #invalidate(Predicate)} matches the given value.
     */
    private boolean isRejected(T value) {
        if (value == null) {
            return false;
        }
        for (Predicate<T> matchesRejectedValue : rejectedValuePredicates) {
            if (matchesRejectedValue.test(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Determines whether the value in this cache is stale, and all threads should block and wait for an updated value.
     */
    private boolean cacheIsStale() {
        RefreshResult<T> currentCachedValue = cachedValue;

        if (currentCachedValue == null) {
            return true;
        }

        if (currentCachedValue.staleTime() == null) {
            return false;
        }

        Instant now = clock.instant();
        return !now.isBefore(currentCachedValue.staleTime());
    }

    /**
     * Determines whether the cached value's prefetch time has passed and we should initiate a pre-fetch on the value using the
     * configured {@link #prefetchStrategy}.
     */
    private boolean shouldInitiateCachePrefetch() {
        RefreshResult<T> currentCachedValue = cachedValue;

        if (currentCachedValue == null) {
            return false;
        }

        if (currentCachedValue.prefetchTime() == null) {
            return false;
        }

        return !clock.instant().isBefore(currentCachedValue.prefetchTime());
    }

    /**
     * Checks whether a refresh backoff is currently active. When a refresh fails, a backoff gate
     * ({@link #nextAllowedRefreshTime}) is set. While the gate is in the future, the cached value
     * is returned without contacting the credential source.
     */
    private boolean refreshRateLimited() {
        Instant nextAllowed = this.nextAllowedRefreshTime;
        return nextAllowed != null && clock.instant().isBefore(nextAllowed);
    }

    /**
     * Returns {@code true} if a non-recoverable error is cached and has not yet expired. While this returns
     * {@code true}, refresh attempts re-raise the cached error without contacting the credential source.
     *
     * <p>Normally called under {@link #refreshLock}; tolerates the lock-acquisition timeout in
     * {@link #acquireRefreshLock(boolean, boolean)}, after which {@link #refreshCache(boolean)} proceeds without the lock.
     */
    private boolean nonRecoverableErrorCached() {
        RuntimeException error = this.cachedNonRecoverableError;
        Instant expiresAt = this.cachedNonRecoverableErrorExpiresAt;
        return error != null && expiresAt != null && clock.instant().isBefore(expiresAt);
    }

    /**
     * Caches a non-recoverable error for a short jittered duration (1-5 seconds). This prevents a caller that catches
     * and retries in a loop from hammering the credential source with requests that are known to fail.
     *
     * <p>Normally called under {@link #refreshLock}; tolerates the lock-acquisition timeout in
     * {@link #acquireRefreshLock(boolean, boolean)}, after which {@link #refreshCache(boolean)} proceeds without the lock.
     */
    private void cacheNonRecoverableError(RuntimeException error, Instant now) {
        this.cachedNonRecoverableError = error;
        int cacheSeconds = NON_RECOVERABLE_ERROR_CACHE_MIN_SECONDS
            + jitterRandom.nextInt(NON_RECOVERABLE_ERROR_CACHE_MAX_SECONDS - NON_RECOVERABLE_ERROR_CACHE_MIN_SECONDS + 1);
        this.cachedNonRecoverableErrorExpiresAt = now.plusSeconds(cacheSeconds);
    }

    /**
     * Initiate a pre-fetch of the data using the configured {@link #prefetchStrategy}.
     */
    private void prefetchCache() {
        prefetchStrategy.prefetch(() -> refreshCache(false));
    }

    /**
     * Perform a blocking refresh of the cached value. How a caller waits for a refresh that is already in flight is described
     * in {@link #acquireRefreshLock(boolean, boolean)}. A caller that waited for the lock re-checks the cached value, the
     * cached non-recoverable error and the refresh backoff, so it reuses the result of the refresh it waited for. In
     * {@link StaleValueBehavior#ALLOW} mode, a caller that waited for the initial fetch uses the value it cached, even if
     * that value is already stale.
     *
     * @param mandatory {@code true} if the cached value is stale (the mandatory refresh window), {@code false} if it has
     *                  reached its prefetch time (the advisory refresh window).
     */
    private void refreshCache(boolean mandatory) {
        try {
            boolean singleFlight = staleValueBehavior == StaleValueBehavior.ALLOW;
            RefreshResult<T> valueBeforeLock = cachedValue;
            boolean lockAcquired = acquireRefreshLock(singleFlight, mandatory);
            if (!lockAcquired && singleFlight) {
                // An advisory caller found a refresh in flight. Use the cached value instead of waiting.
                return;
            }

            try {
                if (singleFlight && valueBeforeLock == null && cachedValue != null) {
                    // The initial fetch completed while this caller waited for the lock.
                    return;
                }

                // Make sure the value was not refreshed while we waited for the lock.
                if (cacheIsStale() || shouldInitiateCachePrefetch()) {
                    // Check if a non-recoverable error is still cached. If so, re-raise it without
                    // contacting the credential source.
                    if (nonRecoverableErrorCached()) {
                        throw cachedNonRecoverableError;
                    }

                    // Another caller may have set the refresh backoff while this caller waited for the lock.
                    if (refreshRateLimited()) {
                        return;
                    }

                    log.debug(() -> "(" + cachedValueName + ") Refreshing cached value.");

                    // It wasn't, call the supplier to update it.

                    if (prefetchStrategyInitialized.compareAndSet(false, true)) {
                        prefetchStrategy.initializeCachedSupplier(this);
                    }

                    try {
                        RefreshResult<T> cachedValue = handleFetchedSuccess(prefetchStrategy.fetch(valueSupplier));
                        this.cachedValue = cachedValue;
                        log.debug(() -> "(" + cachedValueName + ") Successfully refreshed cached value. "
                                        + "Next Prefetch Time: " + cachedValue.prefetchTime() + ". "
                                        + "Next Stale Time: " + cachedValue.staleTime());
                    } catch (RuntimeException t) {
                        cachedValue = handleFetchFailure(t);
                    }
                }
            } finally {
                if (lockAcquired) {
                    refreshLock.unlock();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting to refresh a cached value.", e);
        }
    }

    /**
     * Acquire the {@link #refreshLock} before refreshing.
     *
     * <p>In {@link StaleValueBehavior#ALLOW} mode ({@code singleFlight}), only one refresh is ever in flight, including the
     * initial fetch. A mandatory caller, which includes every caller when no value is cached, waits for the in-flight refresh
     * to complete, however long it takes. An advisory caller doesn't wait at all: if the lock is held, it returns
     * {@code false} and the caller uses the cached value.
     *
     * <p>In {@link StaleValueBehavior#STRICT} mode, a caller waits at most {@link #BLOCKING_REFRESH_MAX_WAIT} and then refreshes
     * without the lock. This rate limits calls to the underlying supplier while giving it a reasonable time to respond.
     *
     * @return {@code true} if the lock was acquired and must be released by the caller.
     */
    private boolean acquireRefreshLock(boolean singleFlight, boolean mandatory) throws InterruptedException {
        if (!singleFlight) {
            return refreshLock.tryLock(BLOCKING_REFRESH_MAX_WAIT.getSeconds(), TimeUnit.SECONDS);
        }
        if (mandatory) {
            refreshLock.lockInterruptibly();
            return true;
        }
        return refreshLock.tryLock();
    }

    /**
     * Perform necessary transformations of the successfully-fetched value based on the stale value behavior of this supplier.
     * A fetched value is used as-is if its staleTime is after now. In ALLOW mode, a fetched value whose staleTime has passed
     * is also used as-is if its {@link RefreshResult#expiration()} is after now: it is inside the mandatory refresh window
     * but has not expired, so it is used and the next call refreshes again.
     *
     * <p>Otherwise the credential source returned credentials that are already expired (expiration, or staleTime if no
     * expiration is specified, at or before now). In ALLOW mode, if a value is already cached, this is treated the same as a
     * failed refresh: the SDK retains the previously cached credentials and applies the refresh backoff. If no value is cached
     * (the initial fetch), this is not a failure: the expired value is cached as-is and returned, and no refresh backoff is
     * applied. The next call finds the cached value stale and refreshes it; if that refresh fails or returns expired
     * credentials again, it is a failed refresh and the refresh backoff applies.
     *
     * <p>In ALLOW mode, when a value is cached, a fetched value is also a failed refresh, whatever its expiration, if a service
     * rejected it (see {@link #invalidate(Predicate)}), or if it has no expiration but the cached value had one when it was
     * fetched. A value fetched without an expiration cannot follow the refresh lifecycle, because the refresh windows and the
     * refresh backoff are computed from the expiration. Values fetched without an expiration keep being refreshed as before.
     */
    private RefreshResult<T> handleFetchedSuccess(RefreshResult<T> fetch) {
        Instant now = clock.instant();

        RefreshResult<T> previousCachedValue = this.cachedValue;
        if (staleValueBehavior == StaleValueBehavior.ALLOW && previousCachedValue != null) {
            if (isRejected(fetch.value())) {
                return failedRefresh(previousCachedValue, now,
                                     "the credential source returned the same credentials that a service rejected", null);
            }
            if (cachedValueHasExpiration && !hasExpiration(fetch)) {
                return failedRefresh(previousCachedValue, now,
                                     "the credential source returned credentials without an expiration", null);
            }
        }

        if (now.isBefore(fetch.staleTime()) || isUnexpiredInAllowMode(fetch, now)) {
            if (!now.isBefore(fetch.staleTime())) {
                log.debug(() -> "(" + cachedValueName + ") Retrieved value is inside the mandatory refresh window but has "
                               + "not expired (expiration " + fetch.expiration() + "). Using it; the next call will refresh "
                               + "again.");
            }
            return useFetchedValue(fetch);
        }

        switch (staleValueBehavior) {
            case STRICT:
                this.nextAllowedRefreshTime = null; // Clear backoff gate on success
                Instant newStale = now.plusSeconds(1);
                log.debug(() -> "(" + cachedValueName + ") Retrieved value expiration is in the past (" + fetch.staleTime() +
                               "). Using expiration of " + newStale);
                return fetch.toBuilder().staleTime(newStale).build(); // Refresh again in 1 second
            case ALLOW:
                // Per spec: when credentials are already cached, a response with Expiration at or before now MUST be treated
                // the same as a failed refresh. Retain previously cached credentials and apply the refresh backoff.
                Instant reportedExpiration = fetch.expiration() != null ? fetch.expiration() : fetch.staleTime();
                if (previousCachedValue != null) {
                    return failedRefresh(previousCachedValue, now,
                                         "the credential source returned credentials that expired at " + reportedExpiration,
                                         null);
                }
                // Initial fetch: this is not a failure. Cache the expired credentials as-is and use them (static stability).
                // No refresh backoff is applied: the cached value is stale, so the next call refreshes it. If that refresh
                // fails or returns expired credentials again, a value is cached and it is a failed refresh with backoff.
                log.warn(() -> "(" + cachedValueName + ") The credential source returned credentials that expired at "
                               + reportedExpiration + ". No other credentials are cached, so the SDK will use them. The next "
                               + "call will attempt to refresh these credentials.");
                return useFetchedValue(fetch);
            default:
                throw new IllegalStateException("Unknown stale-value-behavior: " + staleValueBehavior);
        }
    }

    /**
     * Accepts a fetched value as the result of a successful refresh, and returns it. Clears the state left by failed refreshes
     * and rejections: the refresh backoff, the cached non-recoverable error and the recorded rejected values.
     */
    private RefreshResult<T> useFetchedValue(RefreshResult<T> fetch) {
        this.nextAllowedRefreshTime = null;
        this.cachedNonRecoverableError = null;
        this.cachedNonRecoverableErrorExpiresAt = null;
        this.rejectedValuePredicates.clear();
        this.cachedValueHasExpiration = hasExpiration(fetch);
        return fetch;
    }

    /**
     * Returns {@code true} if the fetched value has an expiration: an {@link RefreshResult#expiration()}, or else a
     * {@link RefreshResult#staleTime()} other than {@link Instant#MAX}. Credential providers return credentials without an
     * expiration with a {@code null} stale time, which is replaced with {@link Instant#MAX} when they are fetched (see
     * {@link #nullStaleTimeAsNeverStaleValueSupplier(Supplier)}).
     */
    private static boolean hasExpiration(RefreshResult<?> fetch) {
        return fetch.expiration() != null || !Instant.MAX.equals(fetch.staleTime());
    }

    /**
     * Perform necessary transformations of the currently-cached value based on the stale value behavior of this supplier.
     */
    private RefreshResult<T> handleFetchFailure(RuntimeException e) {
        log.debug(() -> "(" + cachedValueName + ") Failed to refresh cached value.", e);

        RefreshResult<T> currentCachedValue = cachedValue;
        Instant now = clock.instant();
        if (currentCachedValue == null) {
            // No cached value. Cache the error if it's non-recoverable (protects the source on initial fetch loops).
            if (isNonRecoverable(e, null, now)) {
                cacheNonRecoverableError(e, now);
            }
            throw e;
        }

        if (staleValueBehavior == StaleValueBehavior.ALLOW) {
            // Non-recoverable errors bypass static stability but are cached briefly
            // to protect the credential source from tight retry loops.
            if (isNonRecoverable(e, currentCachedValue, now)) {
                cacheNonRecoverableError(e, now);
                throw e;
            }
            return failedRefresh(currentCachedValue, now, e.getMessage(), e);
        }

        // STRICT: a failure once the cached value is stale is raised. A failure in the prefetch window keeps the cached value.
        if (!now.isBefore(currentCachedValue.staleTime())) {
            throw e;
        }
        return currentCachedValue;
    }

    /**
     * Returns {@code true} if the refresh failure is non-recoverable: the {@link #nonRecoverableErrorPredicate} matches it, or
     * the {@link #nonRecoverableWhenExpiredErrorPredicate} matches it and no unexpired value is cached.
     *
     * @param cachedValue The cached value, or {@code null} if there is none.
     */
    private boolean isNonRecoverable(RuntimeException e, RefreshResult<T> cachedValue, Instant now) {
        if (nonRecoverableErrorPredicate != null && nonRecoverableErrorPredicate.test(e)) {
            return true;
        }
        return nonRecoverableWhenExpiredErrorPredicate != null
               && nonRecoverableWhenExpiredErrorPredicate.test(e)
               && (cachedValue == null || isExpired(cachedValue, now));
    }

    /**
     * Returns {@code true} if the value's {@link RefreshResult#expiration()}, or its {@link RefreshResult#staleTime()} if no
     * expiration is specified, is at or before {@code now}. An invalidated value has expired (see
     * {@link #invalidate(Predicate)}).
     */
    private static boolean isExpired(RefreshResult<?> value, Instant now) {
        Instant expiration = value.expiration() != null ? value.expiration() : value.staleTime();
        return expiration != null && !expiration.isAfter(now);
    }

    /**
     * Handles a failed refresh in {@link StaleValueBehavior#ALLOW} mode: invalidates the cached value if a service rejected it
     * while the refresh was in progress (see {@link #expireIfRejected(RefreshResult, Instant)}), applies the refresh backoff,
     * and returns the value that stays cached. Its stale and prefetch times are otherwise unchanged.
     */
    private RefreshResult<T> failedRefresh(RefreshResult<T> cachedValue, Instant now, String failure, Throwable cause) {
        RefreshResult<T> cachedValueAfterFailure = expireIfRejected(cachedValue, now);
        applyRefreshBackoff(cachedValueAfterFailure, now, failure, cause);
        return cachedValueAfterFailure;
    }

    /**
     * Returns {@code true} if this supplier is in {@link StaleValueBehavior#ALLOW} mode and the fetched value has an
     * {@link RefreshResult#expiration()} that is after now.
     */
    private boolean isUnexpiredInAllowMode(RefreshResult<T> fetch, Instant now) {
        return staleValueBehavior == StaleValueBehavior.ALLOW
               && fetch.expiration() != null
               && now.isBefore(fetch.expiration());
    }

    /**
     * Applies the refresh backoff after a failed refresh: sets {@link #nextAllowedRefreshTime} to now plus
     * {@link #refreshBackoffSeconds(RefreshResult, Instant)}, and logs a warning that includes the failure and when the next
     * refresh will be attempted. The cached value is not changed.
     *
     * @param cachedValueAfterFailure The value that stays cached after the failure. Its remaining lifetime determines the
     *                                backoff.
     * @param now The current time, measured after the call to the credential source returned.
     * @param failure A description of the failure, included in the log message.
     * @param cause The exception from the credential source, or {@code null} if there is none.
     */
    private void applyRefreshBackoff(RefreshResult<T> cachedValueAfterFailure, Instant now, String failure, Throwable cause) {
        long backoffSeconds = refreshBackoffSeconds(cachedValueAfterFailure, now);
        this.nextAllowedRefreshTime = now.plusSeconds(backoffSeconds);

        if (!log.logger().isWarnEnabled()) {
            return;
        }
        Supplier<String> message = () -> "(" + cachedValueName + ") Credential refresh failed: "
                                         + LogSanitizer.escapeControlCharacters(failure)
                                         + ". The SDK will continue using cached credentials. A refresh of these credentials "
                                         + "will be attempted again after " + backoffSeconds + " seconds.";
        if (cause != null) {
            log.warn(message, LogSanitizer.sanitize(cause));
        } else {
            log.warn(message);
        }
    }

    /**
     * Computes how long to wait before contacting the credential source again after a failed refresh. The backoff scales with
     * the remaining lifetime of the cached value, measured at {@code now}:
     *
     * <pre>
     * remaining = max(expiration - now, 0)
     * upper = max(90 seconds, min(remaining / 2, 600 seconds))
     * backoff = uniform_random(60 seconds, upper)
     * </pre>
     *
     * That is a uniformly random delay of at least 60 seconds, with an upper bound of half the remaining lifetime, kept between
     * 90 and 600 seconds. The 90-second floor of the upper bound keeps the backoff jittered near and after expiration.
     *
     * <p>The expiration is {@link RefreshResult#expiration()}, or {@link RefreshResult#staleTime()} if no expiration is
     * specified. Expired values, and a missing cached value, have a remaining lifetime of 0, giving 60-90 seconds. A value
     * with neither an expiration nor a stale time never expires, so it has the longest remaining lifetime, giving 60-600
     * seconds. See {@link #remainingLifetimeSeconds(RefreshResult, Instant)}.
     *
     * @param cachedValueAfterFailure The value that stays cached after the failure, or {@code null} if there is none.
     * @param now The current time, measured after the call to the credential source returned.
     * @return The backoff in seconds, between 60 and 600 inclusive.
     */
    private long refreshBackoffSeconds(RefreshResult<T> cachedValueAfterFailure, Instant now) {
        return refreshBackoffSeconds(remainingLifetimeSeconds(cachedValueAfterFailure, now), jitterRandom);
    }

    /**
     * Picks the refresh backoff for the given remaining lifetime: a uniformly random whole number of seconds from 60 to
     * {@code max(90, min(remainingSeconds / 2, 600))}, both inclusive. Arithmetic is in whole seconds, and
     * {@code remainingSeconds / 2} rounds down, so the result is always within the range the continuous formula allows. The
     * caller adds the result to the current time, so the source is contacted again once that many seconds have passed.
     *
     * @param remainingSeconds The remaining lifetime of the cached value in whole seconds, from
     *                         {@link #remainingLifetimeSeconds(RefreshResult, Instant)}.
     * @param random The source of randomness for the backoff.
     * @return The backoff in seconds, between 60 and 600 inclusive.
     */
    @SdkTestInternalApi
    static long refreshBackoffSeconds(long remainingSeconds, Random random) {
        long upper = clamp(remainingSeconds / 2, BACKOFF_UPPER_BOUND_FLOOR_SECONDS, BACKOFF_UPPER_BOUND_CAP_SECONDS);
        return BACKOFF_MIN_SECONDS + random.nextInt((int) (upper - BACKOFF_MIN_SECONDS + 1));
    }

    /**
     * Returns the remaining lifetime of the given value in whole seconds (rounded down), never negative. The expiration is
     * {@link RefreshResult#expiration()}, or {@link RefreshResult#staleTime()} if no expiration is specified. A {@code null}
     * value has a remaining lifetime of 0. A value with neither an expiration nor a stale time is treated as never expiring,
     * and has a remaining lifetime of {@link Long#MAX_VALUE}.
     */
    @SdkTestInternalApi
    static long remainingLifetimeSeconds(RefreshResult<?> value, Instant now) {
        if (value == null) {
            return 0;
        }
        Instant expiration = value.expiration() != null ? value.expiration() : value.staleTime();
        if (expiration == null) {
            // Not reached for cached values, whose null stale time is replaced with Instant.MAX when they are fetched.
            return Long.MAX_VALUE;
        }
        return Math.max(0, Duration.between(now, expiration).getSeconds());
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(value, max));
    }

    /**
     * Wrap a value supplier with one that replaces a {@code null} {@link RefreshResult#staleTime()} with {@link Instant#MAX}.
     * A {@code null} stale time means the value never becomes stale, the same as a stale time that is not specified, which
     * {@link RefreshResult.Builder} defaults to {@link Instant#MAX}. Credential providers return a {@code null} stale time for
     * credentials without an expiration. Replacing it as each value is fetched means that the prefetch jitter, the
     * {@link #prefetchStrategy}, and the handling of the fetched and cached values never see a {@code null} stale time.
     * As a result, the {@link NonBlocking} prefetch strategy, which schedules background refreshes only for values with a
     * stale time, schedules a background refresh shortly after the prefetch time of these values too.
     */
    private static <T> Supplier<RefreshResult<T>> nullStaleTimeAsNeverStaleValueSupplier(Supplier<RefreshResult<T>> supplier) {
        return () -> {
            RefreshResult<T> result = supplier.get();
            if (result.staleTime() != null) {
                return result;
            }
            return result.toBuilder()
                         .staleTime(Instant.MAX)
                         .build();
        };
    }

    /**
     * Wrap a value supplier with one that jitters its prefetch time, spreading refreshes out over the window between the
     * requested prefetch time and one minute before the stale time.
     *
     * <p>Note that this makes the effective prefetch time non-deterministic. Callers that require the prefetch time they
     * requested to be honored exactly must disable it via {@link Builder#prefetchJitterEnabled(Boolean)}.
     */
    private Supplier<RefreshResult<T>> jitteredPrefetchValueSupplier(Supplier<RefreshResult<T>> supplier,
                                                                     boolean prefetchJitterEnabled) {
        return () -> {
            RefreshResult<T> result = supplier.get();

            if (!prefetchJitterEnabled || result.prefetchTime() == null) {
                return result;
            }

            Duration maxJitter = maxPrefetchJitter(result);
            if (maxJitter.isZero()) {
                return result;
            }

            Instant newPrefetchTime = jitterTime(result.prefetchTime(), Duration.ZERO, maxJitter);
            return result.toBuilder()
                         .prefetchTime(newPrefetchTime)
                         .build();
        };
    }

    private Duration maxPrefetchJitter(RefreshResult<T> result) {
        Instant staleTime = result.staleTime() != null ? result.staleTime() : Instant.MAX;
        Instant oneMinuteBeforeStale = staleTime.minus(1, MINUTES);
        if (!result.prefetchTime().isBefore(oneMinuteBeforeStale)) {
            return Duration.ZERO;
        }

        Duration timeBetweenPrefetchAndStale = Duration.between(result.prefetchTime(), oneMinuteBeforeStale);
        if (timeBetweenPrefetchAndStale.toDays() > 365) {
            // The value will essentially never become stale. The user is likely using this for a value that should be
            // periodically refreshed on a best-effort basis. Use a 5-minute jitter range to respect their requested
            // prefetch time.
            return Duration.ofMinutes(5);
        }

        return timeBetweenPrefetchAndStale;
    }

    private Instant jitterTime(Instant time, Duration jitterStart, Duration jitterEnd) {
        long jitterRange = jitterEnd.minus(jitterStart).toMillis();
        long jitterAmount = Math.abs(jitterRandom.nextLong() % jitterRange);
        return time.plus(jitterStart).plusMillis(jitterAmount);
    }

    private Duration maxStaleFailureJitter(int numFailures) {
        // prevent cycling back through low values
        if (numFailures > 63) {
            return Duration.ofSeconds(10);
        }
        long exponentialBackoffMillis = (1L << numFailures - 1) * 100;
        if (exponentialBackoffMillis <= 0) {
            exponentialBackoffMillis = Long.MAX_VALUE;
        }
        return ComparableUtils.minimum(Duration.ofMillis(exponentialBackoffMillis), Duration.ofSeconds(10));
    }

    @SdkTestInternalApi
    protected Duration maxStaleFailureJitterTest(int numFailures) {
        return maxStaleFailureJitter(numFailures);
    }

    /**
     * Free any resources consumed by the prefetch strategy this supplier is using.
     */
    @Override
    public void close() {
        prefetchStrategy.close();
    }

    /**
     * A Builder for {@link CachedSupplier}, created by {@link #builder(Supplier)}.
     */
    public static final class Builder<T> {
        private final Supplier<RefreshResult<T>> supplier;
        private PrefetchStrategy prefetchStrategy = new OneCallerBlocks();
        private Boolean prefetchJitterEnabled = true;
        private StaleValueBehavior staleValueBehavior = StaleValueBehavior.STRICT;
        private Clock clock = Clock.systemUTC();
        private String cachedValueName = "unknown";
        private Predicate<RuntimeException> nonRecoverableErrorPredicate;
        private Predicate<RuntimeException> nonRecoverableWhenExpiredErrorPredicate;

        private Builder(Supplier<RefreshResult<T>> supplier) {
            this.supplier = supplier;
        }

        /**
         * Configure the way in which data in the cache should be pre-fetched when the data's {@link RefreshResult#prefetchTime()}
         * arrives.
         *
         * By default, this uses the {@link OneCallerBlocks} strategy, which will block a single {@link #get()} caller to update
         * the value.
         */
        public Builder<T> prefetchStrategy(PrefetchStrategy prefetchStrategy) {
            this.prefetchStrategy = prefetchStrategy;
            return this;
        }

        /**
         * Configure the way the cache should behave when a stale value is retrieved or when retrieving a value fails while the
         * cache is stale.
         *
         * By default, this uses {@link StaleValueBehavior#STRICT}.
         */
        public Builder<T> staleValueBehavior(StaleValueBehavior staleValueBehavior) {
            this.staleValueBehavior = staleValueBehavior;
            return this;
        }

        /**
         * Configures a name for the cached value. This name will be included with logs emitted by this supplier, to aid
         * in debugging.
         *
         * By default, this uses "unknown".
         */
        public Builder<T> cachedValueName(String cachedValueName) {
            this.cachedValueName = cachedValueName;
            return this;
        }

        /**
         * Configure a predicate that determines whether an exception represents a non-recoverable refresh failure
         * that should bypass static stability. When the predicate returns {@code true} for a given exception,
         * the exception will be re-thrown immediately without applying the refresh backoff.
         *
         * <p>This is used for errors where the credential source has definitively indicated that the current
         * authentication state is invalid and requires user intervention (e.g., expired SSO tokens,
         * changed user credentials).
         *
         * <p>By default, no exceptions are considered non-recoverable (all failures trigger static stability
         * backoff when {@link StaleValueBehavior#ALLOW} is configured).
         */
        public Builder<T> nonRecoverableErrorPredicate(Predicate<RuntimeException> nonRecoverableErrorPredicate) {
            this.nonRecoverableErrorPredicate = nonRecoverableErrorPredicate;
            return this;
        }

        /**
         * Configure a predicate that determines whether an exception represents a refresh failure that is non-recoverable only
         * when no unexpired value is cached. When the predicate returns {@code true} and there is no cached value, or the
         * cached value has expired, the failure is non-recoverable, as for {@link #nonRecoverableErrorPredicate(Predicate)}.
         * While an unexpired value is cached, the failure is recoverable: with {@link StaleValueBehavior#ALLOW}, the cached
         * value is kept and the refresh backoff applies.
         *
         * <p>A value expires at its {@link RefreshResult#expiration()}, or its {@link RefreshResult#staleTime()} if no
         * expiration is specified. A value invalidated by {@link CachedSupplier#invalidate(Predicate)} has expired.
         *
         * <p>This is used for failures that prevent obtaining a new value but do not affect the cached one. For example, when
         * an SSO token has expired and cannot be refreshed, the role credentials obtained with it still authorize requests
         * until they expire.
         *
         * <p>By default, no exceptions are matched.
         */
        public Builder<T> nonRecoverableWhenExpiredErrorPredicate(
            Predicate<RuntimeException> nonRecoverableWhenExpiredErrorPredicate) {
            this.nonRecoverableWhenExpiredErrorPredicate = nonRecoverableWhenExpiredErrorPredicate;
            return this;
        }

        /**
         * Configure the clock used for this cached supplier. Configurable for testing.
         */
        @SdkTestInternalApi
        public Builder<T> clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * Whether jitter is applied to the {@link RefreshResult#prefetchTime()} returned by the supplier.
         *
         * <p>When enabled (the default), the prefetch time is moved later by a uniformly random amount, up to one minute
         * before the {@link RefreshResult#staleTime()}. This spreads refreshes out so that many suppliers sharing the same
         * refresh schedule do not all contact the underlying source at the same instant.
         *
         * <p>Jitter makes the effective prefetch time non-deterministic, so it must be disabled by callers whose prefetch
         * time carries meaning of its own. Credential providers disable it because the prefetch time is the advisory refresh
         * window, which is required to be a fixed, known distance from credential expiration.
         */
        public Builder<T> prefetchJitterEnabled(Boolean prefetchJitterEnabled) {
            this.prefetchJitterEnabled = prefetchJitterEnabled;
            return this;
        }

        /**
         * Create a {@link CachedSupplier} using the current configuration of this builder.
         */
        public CachedSupplier<T> build() {
            return new CachedSupplier<>(this);
        }
    }

    /**
     * The way in which the cache should be pre-fetched when the data's {@link RefreshResult#prefetchTime()} arrives.
     *
     * @see OneCallerBlocks
     * @see NonBlocking
     */
    @FunctionalInterface
    public interface PrefetchStrategy extends SdkAutoCloseable {
        /**
         * Execute the provided value updater to update the cache. The specific implementation defines how this is invoked.
         */
        void prefetch(Runnable valueUpdater);

        /**
         * Invoke the provided supplier to retrieve the refresh result. This is useful for prefetch strategies to override when
         * they care about the refresh result.
         */
        default <T> RefreshResult<T> fetch(Supplier<RefreshResult<T>> supplier) {
            return supplier.get();
        }

        /**
         * Invoked when the prefetch strategy is registered with a {@link CachedSupplier}.
         */
        default void initializeCachedSupplier(CachedSupplier<?> cachedSupplier) {
        }

        /**
         * Free any resources associated with the strategy. This is invoked when the {@link CachedSupplier#close()} method is
         * invoked.
         */
        @Override
        default void close() {
        }
    }

    /**
     * How the cached supplier should behave when a stale value is retrieved from the underlying supplier or the underlying
     * supplier fails while the cached value is stale.
     */
    public enum StaleValueBehavior {
        /**
         * Strictly treat the stale time. Never return a stale cached value (except when the supplier returns an expired
         * value, in which case the supplier will return the value but only for a very short period of time to prevent
         * overloading the underlying supplier).
         */
        STRICT,

        /**
         * Allow stale values to be returned from the cache with static stability semantics. When a refresh fails, either in
         * the prefetch window or once the cached value is stale, the cached value is kept and returned, even past its stale
         * time.
         *
         * <p>A failed refresh also sets a separate refresh backoff that scales with the cached value's remaining lifetime
         * (until its {@link RefreshResult#expiration()}, or its {@link RefreshResult#staleTime()} if no expiration is
         * specified), measured after the failed call to the underlying supplier returns. The backoff is a uniformly random
         * delay of at least 60 seconds, with an upper bound of half the remaining lifetime, kept between 90 and 600 seconds.
         * A cached value with 20 minutes or more left backs off 1-10 minutes, one with 10 minutes left backs off 1-5 minutes,
         * and one with 3 minutes or less left, or that has expired, backs off 60-90 seconds. A cached value that never
         * expires backs off 1-10 minutes. Until the backoff has passed, {@link CachedSupplier#get()} returns the cached value
         * without calling the underlying supplier. The cached value's stale and prefetch times are not changed.
         *
         * <p>When a value is already cached, a fetched value whose {@link RefreshResult#expiration()} (or, if not specified,
         * whose {@link RefreshResult#staleTime()}) is at or before now counts as a failed refresh. On the initial fetch, when
         * no value is cached, such a value is not a failure: it is cached and returned as-is without a refresh backoff, so the
         * next {@link CachedSupplier#get()} calls the underlying supplier again. If that call fails or also returns an expired
         * value, it is a failed refresh and the backoff applies.
         *
         * <p>If a {@link Builder#nonRecoverableErrorPredicate(Predicate)} is configured and returns {@code true}
         * for the exception, it is re-thrown immediately and no backoff is set. The error is cached for 1-5 seconds, during
         * which refresh attempts re-throw it without calling the underlying supplier.
         *
         * <p>Once a value is cached, only one refresh is in flight at a time. Callers that find the cached value stale wait
         * for the in-flight refresh to complete and reuse its result. Callers that find the cached value past its prefetch
         * time don't wait: they return the cached value. After a non-recoverable error, callers past the prefetch time
         * refresh on their own thread, even with a background prefetch strategy such as {@link NonBlocking}, so that the
         * error reaches them.
         *
         * <p>Value retrieval will never fail as long as the cache has succeeded at least once,
         * unless the error is non-recoverable.
         */
        ALLOW
    }
}
