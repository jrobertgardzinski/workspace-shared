package com.jrobertgardzinski.security.orchestration.roles;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.roles.BootstrapAdmins;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;

import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Grant or revoke a user's roles — the admin action behind flat RBAC. The target must exist; USER
 * can never be removed (it is what "signed in" means). WHO may call this is the boundary's concern
 * (only an admin); this use case is the state change and its outcome.
 *
 * <p>One change is refused: the one that leaves nobody holding ADMIN. Granting roles is itself an
 * admin action, so the administrator who drops their own grant while being the last one locks the
 * door from the inside — nobody left can grant it back. The only way out is the deployment's
 * {@code security.bootstrap-admins}, which is why a deployment that names somebody there is allowed
 * to go ahead: there, an admin still exists, by configuration rather than by a row.
 */
public final class SetUserRoles
        extends AllOrNothing<SetUserRoles.Input, SetUserRoles.Result> {

    private final UserRepository userRepository;
    private final BootstrapAdmins bootstrapAdmins;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public SetUserRoles(
                    UserRepository userRepository,
                    BootstrapAdmins bootstrapAdmins,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.userRepository = userRepository;
        this.bootstrapAdmins = bootstrapAdmins;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<Email> targetCandidate,
            Supplier<Set<Role>> rolesCandidate) {
    }

    public sealed interface Result {

        /** The roles the account holds now. */
        record Updated(Set<Role> roles) implements Result {}

        record NoSuchUser() implements Result {}

        /** The roles the account still holds, so a client can show the truth. */
        record WouldLeaveNoAdmin(Set<Role> roles) implements Result {}

        record NotAnAdmin() implements Result {}

        /** Not an address the domain can construct. */
        record InvalidEmail() implements Result {}

        /** No list of roles, or a name in it that is not one. */
        record UnknownRole() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /**
     * A grant or a revocation as an administrator asks for it. {@code accessToken} is the bearer
     * token as sent; building it throws when there was none. What passes both gates goes on to the change.
     */
    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // both are read BEFORE the elevation is spent: a typo in either must not cost it
        Email target;
        try {
            target = input.targetCandidate().get();
        } catch (InvalidEmailException invalid) {
            return new Result.InvalidEmail();
        }

        Set<Role> roles;
        try {
            roles = input.rolesCandidate().get();
        } catch (IllegalArgumentException unknown) {
            return new Result.UnknownRole();
        }

        // a granted role is a permanent widening of what a session may do, so a stolen admin
        // session must prove itself again before handing one out
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ADMIN_ROLES)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_ROLES);
        }

        return execute(target, roles);
    }

    Result execute(Email target, Set<Role> roles) {

        Optional<User> user = userRepository.findBy(target);

        if (
                user.isEmpty()
        ) {
            return new Result.NoSuchUser();
        }

        if (
                wouldLeaveNoAdmin(user.get(), roles)
        ) {
            return new Result.WouldLeaveNoAdmin(
                    user.get().roles());
        }

        userRepository.setRoles(target, roles);

        return new Result.Updated(
                userRepository.findBy(target).map(User::roles).orElse(Set.of(Role.USER)));
    }

    /**
     * Is this the change that removes the last ADMIN there is?
     *
     * <p>Only a removal can do it, and only when this account is the sole admin ROW and the
     * deployment declares no bootstrap admin. Counting rows is the repository's job; combining that
     * with what the deployment says is this use case's.
     */
    private boolean wouldLeaveNoAdmin(User user, Set<Role> roles) {
        boolean losesAdmin = user.hasRole(Role.ADMIN) && !roles.contains(Role.ADMIN);
        return losesAdmin && userRepository.countAdmins() <= 1 && bootstrapAdmins.admins().isEmpty();
    }
}
