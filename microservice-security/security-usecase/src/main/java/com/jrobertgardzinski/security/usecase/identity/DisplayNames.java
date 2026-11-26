package com.jrobertgardzinski.security.usecase.identity;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.DisplayName;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The names to show for a batch of ids. An id with no account is absent, not an error.
 *
 * <p>Two ways in. A stranger's question arrives as candidates and is counted against its source
 * first: the answer is public, so a per-source window is what keeps a crawler from sweeping the
 * id space at line speed. Whoever already holds the ids asks {@link #of} directly.
 */
public final class DisplayNames {

    /** How many ids one question may carry. */
    public static final int MAX_IDS = 100;

    private final UserRepository userRepository;
    private final SourceThrottle sourceThrottle;

    public DisplayNames(
                    UserRepository userRepository,
                    SourceThrottle sourceThrottle) {
        this.userRepository = userRepository;
        this.sourceThrottle = sourceThrottle;
    }

    /** One account's public name, under the id that was asked about. */
    public record Named(UserId id, DisplayName displayName) {}

    public sealed interface Result {

        /** In the order asked, repeats dropped; a deleted or unknown id is simply not in the answer. */
        record Names(List<Named> users) implements Result {}

        record InvalidId() implements Result {}

        record TooManyIds(int max) implements Result {}

        record Throttled(long retryAfterSeconds) implements Result {}

        /** The question came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}
    }

    public Result execute(Supplier<List<UserId>> idsCandidate, Supplier<IpAddress> sourceCandidate) {

        IpAddress source;
        try {
            source = sourceCandidate.get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableIpAddress();
        }

        SourceThrottle.Decision decision = sourceThrottle.check(source);

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        List<UserId> asked;
        try {
            asked = idsCandidate.get().stream()
                    .distinct()
                    .toList();
        } catch (IllegalArgumentException notAnId) {
            return new Result.InvalidId();
        }

        if (
                asked.size() > MAX_IDS
        ) {
            return new Result.TooManyIds(MAX_IDS);
        }

        Map<UserId, DisplayName> names = of(asked);

        return new Result.Names(
                asked.stream()
                        .filter(names::containsKey)
                        .map(id -> new Named(id, names.get(id)))
                        .toList());
    }

    public Map<UserId, DisplayName> of(Collection<UserId> ids) {
        return userRepository.findAllBy(ids).stream()
                .collect(Collectors.toMap(User::id, user -> DisplayName.of(user.email())));
    }
}
