package com.jrobertgardzinski.security.config.account;

import java.time.Duration;

/**
 * How this deployment closes an account whose content lives in other services.
 *
 * @param purgeTimeout     how long a deletion waits for the content services' outcome before the
 *                         account unlocks again. It is the safety net for a coordinator that
 *                         died, so it must stay ABOVE the content side's own worst case
 * @param awaitPortalPurge false in an identity-only deployment: there is no content anywhere, so
 *                         the account is deleted at once
 */
public record AccountDeletionConfig(Duration purgeTimeout, boolean awaitPortalPurge) {
}
