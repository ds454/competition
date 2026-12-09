package ds454.locomotive.competition.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.util.concurrent.ListenableFuture;

import ds454.locomotive.competition.grpc.CompManagedChannel;
import ds454.locomotive.competition.model.Competition;
import ds454.locomotive.competition.model.CompetitionProgressSnapshot;
import ds454.locomotive.competition.model.User;
import ds454.locomotive.competition.model.UserAchievement;
import ds454.locomotive.competition.model.UserCompetitionProgress;
import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.GetUserAchievementsForGameAppIdRequest;
import ds454.locomotive.generated.grpc.GetUserAchievementsForGameAppIdResponse;
import ds454.locomotive.generated.grpc.GetUserInformationFromSteamIdRequest;
import ds454.locomotive.generated.grpc.GetUserInformationFromSteamIdResponse;
import ds454.locomotive.generated.grpc.SteamServiceGrpc;
import ds454.locomotive.generated.grpc.UserAchievementForGameAppId;
import ds454.locomotive.generated.grpc.problem.Problem;
import ds454.locomotive.generated.grpc.problem.ProblemType;

public class CompetitionProgressRefresher {

    private static final Logger log = LoggerFactory.getLogger(CompetitionProgressRefresher.class);

    private static final long steamDeadlineSec = Long.valueOf(System.getenv("STEAM_SERVICE_TIMEOUT_S"));

    // Testing only. When true, an achievement counts no matter when it was unlocked, so
    // achievements earned before the competition started count too. Optional, defaults to
    // false: anything but "true" (case ignored), including unset, leaves the check on.
    private static final boolean allowCheating = Boolean.parseBoolean(System.getenv("ALLOW_CHEATING"));

    static {
        if (allowCheating)
            log.warn("ALLOW_CHEATING is on: achievements count no matter when they were unlocked");
    }

    private static final SteamServiceGrpc.SteamServiceFutureStub steamServiceAsync = SteamServiceGrpc
            .newFutureStub(CompManagedChannel.ToSteamService.getManagedChannel());

    private final record UserToAchReq(
            User user,
            ListenableFuture<GetUserAchievementsForGameAppIdResponse> progressFuture) {
    }

    private final record UserToInfoReq(
            User user,
            ListenableFuture<GetUserInformationFromSteamIdResponse> infoFuture) {
    }

    /**
     * Builds a fresh snapshot from steam. Expects a competition with at least its
     * gameId, competitors, win conditions, start time and end time loaded.
     *
     * A user steam service can't reach steam for keeps their progress from the
     * stored snapshot, so an outage never wipes progress out. Steam service
     * reports a private or deleted account the same way, so those users' accounts
     * are looked up first, and a private or deleted one counts as no progress. Fails, so nothing
     * gets saved, if steam service can't be reached or steam can't be reached for
     * any user. A user steam returns any other problem for (e.g. a private
     * profile) is counted as having no progress, so one user can't block the
     * whole competition from refreshing.
     *
     * @param storedSnapshot the snapshot being replaced. Only loaded when a user
     *                       needs it.
     */
    public static Result<CompetitionProgressSnapshot, Problem> getCompetitionProgressSnapshot(
            Competition competition, Supplier<CompetitionProgressSnapshot> storedSnapshot) {
        log.debug("Refreshing competition {}...", competition.getUuid());

        var requests = new ArrayList<UserToAchReq>(competition.getCompetitors().size());

        // The game id was checked to be a steam app id when the competition was made
        var appId = Long.parseLong(competition.getGameId());

        // Make the requests in parallel
        for (User user : competition.getCompetitors()) {
            var request = steamServiceAsync
                    .withDeadlineAfter(steamDeadlineSec, TimeUnit.SECONDS)
                    .getUserAchievementsForGameAppId(
                            GetUserAchievementsForGameAppIdRequest
                                    .newBuilder()
                                    .setAppId(appId)
                                    .setSteamId(user.getSteamid())
                                    .build());

            requests.add(new UserToAchReq(user, request));
        }

        // Wait for every response, then build each user's progress
        var usersProgress = new ArrayList<UserCompetitionProgress>(requests.size());
        List<User> unreachable = new ArrayList<>();
        try {
            for (var request : requests) {
                var response = request.progressFuture().get();
                if (response.hasProblem() && response.getProblem().getProblem() == ProblemType.UnableToConnectToSteam)
                    unreachable.add(request.user());
                else
                    usersProgress.add(buildUserProgress(competition, request.user(), response));
            }
        } catch (InterruptedException | ExecutionException e) {
            if (e instanceof InterruptedException)
                Thread.currentThread().interrupt();
            log.error("Call to steam service failed", e instanceof ExecutionException ? e.getCause() : e);

            // Shut all the calls down
            for (var request : requests)
                request.progressFuture().cancel(true);

            return new Result.Failure<>(Problem
                    .newBuilder()
                    .setProblem(ProblemType.UnableToConnectToSteam)
                    .setMessage("Unable to load achievement progress from steam")
                    .build());
        }

        // Steam service can't tell an outage from a private or deleted account when
        // loading achievements, so ask about the account. Done after the achievement
        // calls so it only costs anything when something already went wrong.
        unreachable = withoutUnreadableAccounts(competition, unreachable, usersProgress);

        // Nothing new came from steam, so the stored snapshot is still the latest
        if (usersProgress.isEmpty()) {
            log.warn("Steam couldn't be reached for any user in competition {}, keeping the stored snapshot",
                    competition.getUuid());
            return new Result.Failure<>(Problem
                    .newBuilder()
                    .setProblem(ProblemType.UnableToConnectToSteam)
                    .setMessage("Unable to load achievement progress from steam")
                    .build());
        }

        if (!unreachable.isEmpty()) {
            var stored = storedSnapshot.get();
            for (User user : unreachable) {
                log.warn("Steam couldn't be reached for user {} in competition {}, keeping their stored progress",
                        user.getUuid(), competition.getUuid());
                usersProgress.add(storedUserProgress(competition, user, stored));
            }
        }

        var now = Instant.now().getEpochSecond();

        // Ranks the users
        var snapshot = new CompetitionProgressSnapshot(now, usersProgress);
        log.debug("Refreshed competition {}", competition.getUuid());
        return new Result.Success<>(snapshot);
    }

    /**
     * Looks up the account of every user achievements couldn't be loaded for, in
     * parallel. A private or deleted account (steam answered, so steam isn't down)
     * gets no progress, added to usersProgress. Returns the users still unreachable:
     * the account is public, or it couldn't be looked up either.
     */
    private static List<User> withoutUnreadableAccounts(
            Competition competition, List<User> unreachable, List<UserCompetitionProgress> usersProgress) {
        if (unreachable.isEmpty())
            return unreachable;

        var checks = new ArrayList<UserToInfoReq>(unreachable.size());
        for (User user : unreachable) {
            var check = steamServiceAsync
                    .withDeadlineAfter(steamDeadlineSec, TimeUnit.SECONDS)
                    .getUserInformationFromSteamId(
                            GetUserInformationFromSteamIdRequest
                                    .newBuilder()
                                    .setSteamId(user.getSteamid())
                                    .build());
            checks.add(new UserToInfoReq(user, check));
        }

        var stillUnreachable = new ArrayList<User>(unreachable.size());
        for (var check : checks) {
            var accountProblem = unreadableAccountProblem(competition, check);
            if (accountProblem == null) {
                stillUnreachable.add(check.user());
                continue;
            }

            usersProgress.add(buildUserProgress(competition, check.user(),
                    GetUserAchievementsForGameAppIdResponse.newBuilder().setProblem(accountProblem).build()));
        }
        return stillUnreachable;
    }

    // The problem if the user's steam account is private or doesn't exist, otherwise null
    private static Problem unreadableAccountProblem(Competition competition, UserToInfoReq check) {
        try {
            var response = check.infoFuture().get();
            if (!response.hasProblem())
                return null;

            var type = response.getProblem().getProblem();
            if (type == ProblemType.SteamAccountIsPrivate || type == ProblemType.InvalidSteamID)
                return response.getProblem();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            check.infoFuture().cancel(true);
        } catch (ExecutionException e) {
            log.warn("Unable to look up the steam account of user {} in competition {}: {}",
                    check.user().getUuid(), competition.getUuid(), e.getCause().toString());
        }
        return null;
    }

    /**
     * A user's progress as the stored snapshot has it. A user it doesn't have (or
     * no stored snapshot) gets no progress, like a new competition's snapshot.
     */
    private static UserCompetitionProgress storedUserProgress(
            Competition competition, User user, CompetitionProgressSnapshot stored) {
        if (stored != null) {
            for (var entry : stored.getProgress())
                if (entry.getUser().getUuid().equals(user.getUuid()))
                    return new UserCompetitionProgress(user, entry.getProgress(), null);
        }

        List<UserAchievement> none = new ArrayList<>(competition.getWinConditions().size());
        for (var winCondition : competition.getWinConditions())
            none.add(new UserAchievement(winCondition.getAchievementId(), false, null));
        return new UserCompetitionProgress(user, none, null);
    }

    /**
     * One user's progress on the win conditions. An achievement only counts if it
     * was unlocked during the competition: players can relock and re-earn
     * achievements, and ones earned before the start shouldn't count.
     */
    private static UserCompetitionProgress buildUserProgress(
            Competition competition, User user, GetUserAchievementsForGameAppIdResponse response) {

        // Map achievement ids to what steam says about them for this user
        var steamProgress = new HashMap<String, UserAchievementForGameAppId>();
        if (response.hasProblem()) {
            log.warn("Steam returned problem {} for user {} in competition {}, counting them as having no progress",
                    response.getProblem().getProblem(), user.getUuid(), competition.getUuid());
        } else {
            for (var achievement : response.getAchievements().getAchievmentList())
                steamProgress.put(achievement.getAchievementName(), achievement);
        }

        List<UserAchievement> progress = new ArrayList<>(competition.getWinConditions().size());
        for (var winCondition : competition.getWinConditions()) {
            var fromSteam = steamProgress.get(winCondition.getAchievementId());

            var completed = fromSteam != null
                    && fromSteam.getCompleted()
                    && (allowCheating
                            || (fromSteam.getTimeCompleted() >= competition.getStartTime()
                                    && fromSteam.getTimeCompleted() <= competition.getEndTime()));

            // Completion time is only set for completed achievements, never null when completed
            progress.add(new UserAchievement(
                    winCondition.getAchievementId(),
                    completed,
                    completed ? fromSteam.getTimeCompleted() : null));
        }

        return new UserCompetitionProgress(user, progress, null);
    }
}
