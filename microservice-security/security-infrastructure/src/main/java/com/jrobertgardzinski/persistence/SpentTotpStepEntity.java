package com.jrobertgardzinski.persistence;

import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

/**
 * Row of {@code spent_totp_steps} (V3): the highest TOTP step a factor has been signed in with.
 * {@code factorId} is the factor's key in {@code enrolled_factors} ("email|type"); the step is a
 * count of 30-second periods since the epoch, which is all a code is ever checked against.
 */
@MappedEntity("spent_totp_steps")
record SpentTotpStepEntity(@Id String factorId, long highestStep) {
}
