package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.TransactionBoundary;
import com.jrobertgardzinski.security.application.account.AccountDeletionService;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;

import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import java.util.List;

import static com.jrobertgardzinski.MaskedEmail.masked;

/**
 * Clock-driven edge of the saga: periodically rolls back deletions whose purge confirmation never
 * arrived. Off in the test environment — the Gherkin steps drive the service directly, with
 * the steerable clock deciding what "overdue" means.
 */
@Singleton
@Requires(notEnv = "test")
class AccountDeletionTimeouts {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(AccountDeletionTimeouts.class);

    private final AccountDeletionService accountDeletionService;
    private final TransactionBoundary transactionBoundary;
    private final AccountDeletionConfig config;

    AccountDeletionTimeouts(AccountDeletionService accountDeletionService,
                            TransactionBoundary transactionBoundary,
                            AccountDeletionConfig config) {
        this.accountDeletionService = accountDeletionService;
        this.transactionBoundary = transactionBoundary;
        this.config = config;
    }

    @Scheduled(fixedDelay = "30s", initialDelay = "30s")
    void tick() {
        try {
            List<String> unlocked = transactionBoundary.execute(accountDeletionService::compensateOverdue);
            for (String email : unlocked) {
                LOG.warn("account deletion compensated (no portal outcome in {}) for {}",
                        config.purgeTimeout(), masked(email));
            }
        } catch (RuntimeException sweepFailed) {
            // the same rule the retention reapers follow: a tick that cannot run is not a request
            // that fails, and it must not be the last one. This is the ONLY thing that ever unlocks
            // an account whose portal outcome never arrived, so a scheduler that stops here leaves
            // people locked out of their own accounts with nothing else coming to free them.
            LOG.warn("the deletion timeout sweep could not run: {}", sweepFailed.toString());
        }
    }
}
