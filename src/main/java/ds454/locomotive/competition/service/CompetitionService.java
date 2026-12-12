package ds454.locomotive.competition.service;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import ds454.locomotive.competition.game.GameCatalog;
import ds454.locomotive.competition.game.GameInfo;
import ds454.locomotive.competition.model.Competition;
import ds454.locomotive.competition.model.CompetitionInvitation;
import ds454.locomotive.competition.model.User;
import ds454.locomotive.competition.repository.CompetitionRepository;
import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.competition.*;
import ds454.locomotive.generated.grpc.problem.Problem;
import ds454.locomotive.generated.grpc.problem.ProblemType;
import ds454.locomotive.generated.grpc.problem.ProblemsList;

@Service
public class CompetitionService {
    private static final Logger log = LoggerFactory.getLogger(CompetitionService.class);

    // How many seconds between competition refreshes
    private static final long competitionRefreshPeriodSeconds = Long
            .valueOf(System.getenv("COMPETITION_REFRESH_PERIOD_S"));

    private static final int compNameMaxLen = Integer.valueOf(System.getenv("COMPETITION_NAME_MAX_LEN"));
    private static final int compMinLen = Integer.valueOf(System.getenv("COMPETITION_MIN_LEN_SEC"));
    private static final int compMaxLen = Integer.valueOf(System.getenv("COMPETITION_MAX_LEN_SEC"));

    // We can only cancel competitions that haven't started yet or are running. We
    // cannot cancel a competition that is finalizing, finished, or already
    // cancelled.
    private static final EnumSet<CompetitionState> cancellable = EnumSet.of(
            CompetitionState.NOT_STARTED,
            CompetitionState.RUNNING);

    private static final EnumSet<CompetitionState> notStarted = EnumSet.of(CompetitionState.NOT_STARTED);

    // FullCompetition only carries a snapshot in these states.
    private static final EnumSet<CompetitionState> hasSnapshot = EnumSet.of(
            CompetitionState.RUNNING,
            CompetitionState.FINALIZING,
            CompetitionState.FINISHED);

    private static final String onePlayerReason = "Cannot have a competition with only one player";
    private static final String hostDeletedReason = "The host deleted their account";

    private final CompetitionRepository compRepo;

    // Where game names and achievements come from
    private final GameCatalog gameCatalog;

    public CompetitionService(CompetitionRepository compRepo, GameCatalog gameCatalog) {
        this.compRepo = compRepo;
        this.gameCatalog = gameCatalog;
    }

    public Result<ds454.locomotive.generated.grpc.competition.FullCompetition, ProblemsList> makeCompetition(
            String uuid,
            String steamId,
            MakeCompetitionRequest request) {

        var compProblems = getCompetitionProblems(request);
        if (compProblems.isPresent()) {
            var problems = compProblems.get();
            log.debug("Found {} problems with makeCompetition request", problems.getProblemsCount());
            return new Result.Failure<>(problems);
        }

        var now = Instant.now().getEpochSecond();

        long appId;
        try {
            appId = Long.parseLong(request.getGameId());
        } catch (NumberFormatException e) {
            return new Result.Failure<>(ProblemsList.newBuilder()
                    .addProblems(makeInvalidInput("game_id", "Game id must be a steam app id")).build());
        }

        GameInfo game;
        switch (gameCatalog.getGame(appId)) {
            case Result.Success(GameInfo found) -> game = found;
            case Result.Failure(Problem problem) -> {
                return new Result.Failure<>(ProblemsList.newBuilder().addProblems(problem).build());
            }
        }

        // Only the requested achievements become win conditions. Report every unknown
        // id at once.
        // Duplicate ids are dropped first so each unknown id is only reported once.
        var problems = ProblemsList.newBuilder();
        var winConditions = new HashSet<ds454.locomotive.competition.model.GameAchievement>();
        for (String achievementId : request.getWinConditionsList().stream().distinct().toList()) {
            var achievement = game.achievements().get(achievementId);
            if (achievement == null) {
                problems.addProblems(makeInvalidInput("win_conditions",
                        "This game does not have an achievement with id " + achievementId));
            } else {
                winConditions.add(achievement);
            }
        }
        if (problems.getProblemsCount() > 0) {
            log.debug("Found {} unknown win conditions", problems.getProblemsCount());
            return new Result.Failure<>(problems.build());
        }

        log.debug("Making new competition model");
        var newCompetition = new ds454.locomotive.competition.model.Competition(
                request.getName(),
                request.getGameId(),
                game.name(),
                new User(uuid, steamId),
                request.getStartTime(),
                request.getEndTime(),
                winConditions);

        newCompetition
                .getInvitations()
                .addAll(
                        request
                                .getOtherCompetitorsList()
                                .stream()
                                .map(otherCompetitor -> new CompetitionInvitation(otherCompetitor, now))
                                .toList());

        log.debug("Saving new competition model to db");
        var success = compRepo.save(newCompetition);
        var result = modelToFullCompetition(success, uuid);

        return new Result.Success<>(result);
    }

    public Result<ds454.locomotive.generated.grpc.competition.FullCompetition, Problem> getCompetitionProgress(
            String uuid,
            String requester) {
        var parsedId = parseCompetitionId(uuid);
        if (parsedId.isEmpty())
            return new Result.Failure<>(competitionDoesNotExist("id"));
        var compId = parsedId.get();

        var threadId = UUID.randomUUID().toString();
        var hasRefreshLock = tryLock(compId, requester, threadId);

        // Someone else is refreshing the data, just return the current data
        if (!hasRefreshLock)
            return getStoredCompetition(compId, requester);

        // We need to refresh the data
        var fromRepo = compRepo.getCompetitionWithoutSnapshot(compId, requester);
        if (fromRepo.isEmpty())
            return new Result.Failure<>(competitionDoesNotExist("id"));
        var result = CompetitionProgressRefresher.getCompetitionProgressSnapshot(fromRepo.get(),
                () -> compRepo.getCompetitionProgressSnapshot(compId, requester)
                        .map(ds454.locomotive.competition.model.Competition::getSnapshot)
                        .orElse(null));

        var competition = fromRepo.get();
        ds454.locomotive.competition.model.CompetitionProgressSnapshot newSnapshot;
        switch (result) {
            case Result.Success(ds454.locomotive.competition.model.CompetitionProgressSnapshot s) -> {
                // The repo query takes care of making sure this is the most up to date version
                // by using the thread id
                compRepo.updateCompetitionSnapshot(compId, requester, threadId, s);
                newSnapshot = s;
            }
            case Result.Failure(Problem f) -> {
                // The refresh failed, but the stored snapshot is still worth showing. Its
                // timestamp tells the client how old it is. The lock is left alone, so the
                // next refresh is tried once the period is up.
                log.error("Refreshing competition {} failed, returning the stored snapshot instead: {} {}",
                        compId, f.getProblem(), f.getMessage());
                return getStoredCompetition(compId, requester);
            }
        }

        return new Result.Success<>(modelToFullCompetition(competition, newSnapshot, requester));
    }

    // The competition and its snapshot as they're stored now, without refreshing.
    private Result<ds454.locomotive.generated.grpc.competition.FullCompetition, Problem> getStoredCompetition(
            UUID compId, String requester) {
        var fromRepo = compRepo.findByUuid(compId, requester);
        if (fromRepo.isEmpty())
            return new Result.Failure<>(competitionDoesNotExist("id"));

        return new Result.Success<>(modelToFullCompetition(fromRepo.get(), requester));
    }

    public List<ds454.locomotive.generated.grpc.competition.ShortCompetition> getCompetitions(String uuid,
            GetCompetitionsRequest request) {
        log.debug("Getting competitions for user {}", uuid);

        List<ds454.locomotive.competition.model.Competition> modelCompetitions = compRepo.findByCompetitorsUuid(uuid);

        // Sort it so it's already in the right order for frontend
        Collections.sort(modelCompetitions);

        if (modelCompetitions.isEmpty())
            log.debug("User {} is not in any competitions", uuid);
        else
            log.debug("User {} is in {} competitions", uuid, modelCompetitions.size());

        var grpcCompetitions = modelCompetitions.stream().map(CompetitionService::modelToShortCompetition).toList();

        return grpcCompetitions;
    }

    public Result<ds454.locomotive.generated.grpc.competition.CompetitionState, Problem> getCompetitionState(
            String competitionId,
            String requesterUuid) {
        var compId = parseCompetitionId(competitionId);
        if (compId.isEmpty())
            return new Result.Failure<>(competitionDoesNotExist("competition_id"));

        var repoComp = compRepo.getCompetitionState(compId.get(), requesterUuid);

        if (repoComp.isEmpty()) {
            log.debug("Either the competition {} does not exist, or user {} is not able to see it.", competitionId,
                    requesterUuid);
            return new Result.Failure<>(competitionDoesNotExist("competition_id"));
        }

        return new Result.Success<>(repoComp.get().getState());
    }

    public Result<List<String>, Problem> getPendingInvitationsForCompetition(String requesterUuid,
            GetCompetitionPendingInvitationsRequest request) {

        // Make sure the competition exists
        var compId = parseCompetitionId(request.getCompetitionId());
        if (compId.isEmpty())
            return new Result.Failure<>(competitionDoesNotExist("competition_id"));

        var repoCompetition = compRepo.findById(compId.get());
        if (repoCompetition.isEmpty()) {
            return new Result.Failure<>(competitionDoesNotExist("competition_id"));
        }

        // Make sure the requester is the host of the competition
        var competition = repoCompetition.get();
        if (!competition.getHost().getUuid().equals(requesterUuid)) {
            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.InsufficientPermissions)
                    .setField("uuid").setMessage("Insufficient Permissions").build());
        }

        return new Result.Success<List<String>, Problem>(
                competition
                        .getInvitations()
                        .stream()
                        .map(t -> t.getUserUuid())
                        .toList());
    }

    public List<ds454.locomotive.generated.grpc.competition.ShortCompetition> getCompetitionInvites(
            String requesterUuid) {
        var competitions = compRepo.getInvitations(requesterUuid);
        log.debug("User {} has {} invitations", requesterUuid, competitions.size());

        // Same order as getCompetitions, so the frontend doesn't have to sort
        Collections.sort(competitions);

        var grpcCompetitions = competitions.stream().map(CompetitionService::modelToShortCompetition).toList();

        return grpcCompetitions;
    }

    public Optional<Problem> handleCompetitionInvitation(
            String competitionId, String inviteeUuid, String inviteeSteamid, HandleCompetitionAction action) {

        var now = Instant.now().getEpochSecond();

        // Get the competition
        var parsedId = parseCompetitionId(competitionId);
        if (parsedId.isEmpty())
            return Optional.of(competitionDoesNotExist("competition_id"));
        var compId = parsedId.get();

        var repoCompetition = compRepo.findById(compId);
        if (repoCompetition.isEmpty()) {
            log.debug("Competition {} does not exist", competitionId);
            return Optional.of(competitionDoesNotExist("competition_id"));
        }
        var competition = repoCompetition.get();

        // Make sure the user is actually invited
        if (!competition.getInvitations().contains(new CompetitionInvitation(inviteeUuid))) {
            log.debug("User {} is not invited to competition {}", inviteeUuid, competitionId);
            return Optional.of(
                    Problem.newBuilder().setProblem(ProblemType.UserNotInvitedToCompetition).build());
        }

        // Check that we can still accept the invitation
        // If the competition has already started
        if (competition.getStartTime() < now)
            return Optional.of(
                    Problem.newBuilder().setProblem(ProblemType.CompetitionAlreadyStarted).build());

        long documentsUpdated;
        switch (action) {
            // If we accept the invitation, remove the user from the invitations array and
            // place them in the competitors array.
            case Accept:
                documentsUpdated = compRepo.acceptCompetitionInvitation(compId, inviteeUuid,
                        inviteeSteamid);
                break;

            // If we decline the invitation, just remove the user from the invitations
            // array.
            case Decline:
                documentsUpdated = compRepo.declineCompetitionInvitation(compId, inviteeUuid);
                break;

            default:
            case UNRECOGNIZED:
                log.error("Received competition invitation action {}, which is unrecognized.", action);
                return Optional.of(Problem.newBuilder().setProblem(ProblemType.ServerError).build());
        }

        if (documentsUpdated == 0) {
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.CompetitionAlreadyStarted)
                    .setMessage("The competition has already started").build());
        }

        return Optional.empty();
    }

    public Optional<Problem> cancelCompetition(String competitionId, String userUuid) {
        var parsedId = parseCompetitionId(competitionId);
        if (parsedId.isEmpty())
            return Optional.of(competitionDoesNotExist("competition_id"));
        var uuid = parsedId.get();

        var repoComp = compRepo.findById(uuid);
        if (repoComp.isEmpty()) {
            log.debug("Competition {} does not exist", competitionId);
            return Optional.of(competitionDoesNotExist("competition_id"));
        }
        var competition = repoComp.get();

        // Check to make sure the user is the host
        if (!competition.getHost().getUuid().equals(userUuid)) {
            log.debug("User {} is not the host of competition {}, and cannot cancel it.", userUuid, competitionId);
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.InsufficientPermissions).build());
        }

        // Check and make sure the competition is cancellable, either NOT_STARTED or
        // RUNNING. Using an EnumSet is speedy quick
        if (!cancellable.contains(competition.getState())) {
            log.debug("Competition {} is in the state {}, so is unable to be cancelled.", uuid.toString(),
                    competition.getState().toString());
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.CompetitionAlreadyEnded)
                    .setMessage("It is too late to cancel the competition").build());
        }

        // Cancel, not delete, the competition
        var response = compRepo.cancelCompetition(uuid, cancellable, CompetitionState.CANCELLED, null);
        if (response == 0) {
            log.debug("Unable to cancel competition {} when we thought we could", uuid);
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.ServerError)
                    .setMessage("Unable to cancel competition").build());
        }

        return Optional.empty();
    }

    /**
     * Removes every trace of a user from competitions: hosting, competing,
     * invitations and snapshots. Only returns a problem if something throws; a
     * user in no competitions is a success. Safe to call again on failure.
     */
    public Optional<Problem> deleteUser(String userUuid) {
        try {
            var competitions = compRepo.findCompetitionsInvolvingUser(userUuid);
            log.debug("Removing user {} from {} competitions", userUuid, competitions.size());

            for (var competition : competitions)
                removeUserFromCompetition(competition, userUuid);

            return Optional.empty();
        } catch (RuntimeException e) {
            log.error("Failed to remove user {} from competitions", userUuid, e);
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.ServerError)
                    .setMessage("Unable to delete user's competition data").build());
        }
    }

    private void removeUserFromCompetition(Competition competition, String userUuid) {
        var compId = competition.getUuid();

        var remaining = competition.getCompetitors().stream()
                .filter(user -> !user.getUuid().equals(userUuid))
                .toList();

        // Nobody left to keep it for
        if (remaining.isEmpty()) {
            log.debug("Competition {} has no competitors left, deleting it", compId);
            compRepo.deleteById(compId);
            return;
        }

        // Running and upcoming competitions get re-ranked. Ones that are over keep their
        // results: everyone keeps their rank, even if that leaves a gap.
        var active = cancellable.contains(competition.getState());
        var snapshot = active
                ? rerankWithoutUser(competition, userUuid, remaining)
                : (competition.getSnapshot() == null ? null : competition.getSnapshot().withoutUser(userUuid));

        // If they hosted it, the highest ranked player takes over. The snapshot can be
        // missing players (accepting an invitation doesn't add them to it), so fall
        // back to any remaining competitor.
        var host = competition.getHost();
        var hostDeleted = host == null || userUuid.equals(host.getUuid());
        if (hostDeleted) {
            host = (snapshot == null || snapshot.getProgress().isEmpty())
                    ? remaining.get(0)
                    : snapshot.getProgress().get(0).getUser();
            log.debug("User {} is the new host of competition {}", host.getUuid(), compId);
        }
        host = new User(host);

        // A new lock token makes any refresh already in flight drop its write
        var lockToken = UUID.randomUUID().toString();

        // A competition that hasn't started yet doesn't go ahead without its host.
        // Only matches while it's still NOT_STARTED, so one that started in the
        // meantime isn't cancelled for this reason.
        if (hostDeleted && competition.getState() == CompetitionState.NOT_STARTED) {
            log.debug("Host of competition {} deleted their account before it started, cancelling it", compId);
            cancelWhileRemovingUser(compId, userUuid, host, snapshot, lockToken, notStarted, hostDeletedReason);
            return;
        }

        if (active && remaining.size() == 1) {
            log.debug("Competition {} would only have one player, cancelling it", compId);
            cancelWhileRemovingUser(compId, userUuid, host, snapshot, lockToken, cancellable, onePlayerReason);
            return;
        }

        var updated = compRepo.removeUserFromCompetition(compId, userUuid, host, snapshot, lockToken, 0L);
        if (updated == 0)
            log.debug("Competition {} was deleted before user {} could be removed from it", compId, userUuid);
    }

    private void cancelWhileRemovingUser(UUID compId, String userUuid, User host,
            ds454.locomotive.competition.model.CompetitionProgressSnapshot snapshot, String lockToken,
            EnumSet<CompetitionState> fromStates, String reason) {
        var updated = compRepo.removeUserAndCancel(compId, userUuid, host, snapshot, lockToken, 0L,
                fromStates, CompetitionState.CANCELLED, reason);
        // The state changed between reading and writing. Throwing lets the caller
        // retry, which reads it fresh.
        if (updated == 0)
            throw new IllegalStateException("Competition " + compId + " changed state while removing user");
    }

    // The snapshot without the user, re-ranked. If nobody else is in it yet, everyone
    // remaining starts at zero, like a new competition.
    private static ds454.locomotive.competition.model.CompetitionProgressSnapshot rerankWithoutUser(
            Competition competition, String userUuid, List<User> remaining) {
        var old = competition.getSnapshot();
        var others = old == null
                ? List.<ds454.locomotive.competition.model.UserCompetitionProgress>of()
                : old.getProgress().stream()
                        .filter(entry -> !entry.getUser().getUuid().equals(userUuid))
                        .toList();

        if (others.isEmpty())
            return ds454.locomotive.competition.model.CompetitionProgressSnapshot.BuildEmpty(remaining,
                    competition.getWinConditions());

        // This constructor ranks
        return new ds454.locomotive.competition.model.CompetitionProgressSnapshot(old.getTimestamp(), others);
    }

    private Optional<ProblemsList> getCompetitionProblems(MakeCompetitionRequest request) {
        var problems = ProblemsList.newBuilder();

        // Check the name
        if (request.getName().isBlank()) {
            problems.addProblems(makeInvalidInput("name", "Competition name is missing"));
        }
        if (request.getName().length() > compNameMaxLen) {
            problems.addProblems(makeInvalidInput("name", "Competition name is too long, max 32 letters"));
        }

        // Check that the start time is valid
        var now = Instant.now().getEpochSecond();
        if (request.getStartTime() == 0) {
            problems.addProblems(makeInvalidInput("start_time", "Start time is required"));
        } else if (request.getStartTime() < now) {
            problems.addProblems(makeInvalidInput("start_time", "Start time must be in the future"));
        }

        // Check that the end time is valid
        if (request.getEndTime() == 0) {
            problems.addProblems(makeInvalidInput("end_time", "End time is required"));
        } else if (request.getEndTime() < now) {
            problems.addProblems(makeInvalidInput("end_time", "End time must be in the future"));
        }

        // Need the inputs to make sense before continuing
        if (problems.getProblemsCount() > 0)
            return Optional.of(problems.build());

        // Check the relationship between start and end time
        var compLen = request.getEndTime() - request.getStartTime();

        // Check that end time was before start time
        if (compLen < 0) {
            problems.addProblems(makeInvalidInput("end_time", "End time must be after start time"));
        } else if (compLen < compMinLen) {
            problems.addProblems(makeInvalidInput("end_time", "Competition is too short"));
        } else if (compLen > compMaxLen) {
            problems.addProblems(makeInvalidInput("end_time", "Competition is too long"));
        }

        // Check that at least one person is invited so we can have at least two players
        if (request.getOtherCompetitorsCount() < 1) {
            problems.addProblems(makeInvalidInput("other_competitors", "Must invite at least one other user"));
        }

        // We need at least one win condition
        if (request.getWinConditionsCount() == 0) {
            problems.addProblems(makeInvalidInput("win_conditions", "Must have at least one win condition"));
        }

        return problems.getProblemsCount() == 0 ? Optional.empty() : Optional.of(problems.build());
    }

    // Parses a competition id from a request. Empty if it isn't a uuid: such a
    // competition can't exist, so callers report CompetitionDoesNotExist.
    private static Optional<UUID> parseCompetitionId(String competitionId) {
        try {
            return Optional.of(UUID.fromString(competitionId));
        } catch (IllegalArgumentException e) {
            log.debug("Competition id {} is not a uuid", competitionId);
            return Optional.empty();
        }
    }

    private static Problem competitionDoesNotExist(String field) {
        return Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist).setField(field)
                .setMessage("Competition does not exist").build();
    }

    private static Problem makeInvalidInput(String field, String message) {
        return Problem.newBuilder().setProblem(ProblemType.InvalidInput).setField(field).setMessage(message).build();
    }

    private static ds454.locomotive.generated.grpc.competition.ShortCompetition modelToShortCompetition(
            ds454.locomotive.competition.model.Competition comp) {

        var partial = ds454.locomotive.generated.grpc.competition.ShortCompetition
                .newBuilder()
                .setId(comp.getUuid().toString())
                .setName(comp.getName())
                .setGameName(comp.getGameName())
                .setStartTime(comp.getStartTime())
                .setEndTime(comp.getEndTime())
                .setState(comp.getState())
                .setWinConditionCount(comp.getWinConditions().size());

        if (comp.getCancellationReason() != null)
            partial.setCancellationReason(comp.getCancellationReason());

        return partial.build();
    }

    private static ds454.locomotive.generated.grpc.competition.FullCompetition modelToFullCompetition(
            ds454.locomotive.competition.model.Competition comp, String requester) {
        return modelToFullCompetition(comp, comp.getSnapshot(), requester);
    }

    // Uses the given snapshot rather than the one on comp, which may not have been
    // loaded or may be stale.
    private static ds454.locomotive.generated.grpc.competition.FullCompetition modelToFullCompetition(
            ds454.locomotive.competition.model.Competition comp,
            ds454.locomotive.competition.model.CompetitionProgressSnapshot snapshot,
            String requester) {

        var partial = ds454.locomotive.generated.grpc.competition.FullCompetition
                .newBuilder()
                .setId(comp.getUuid().toString())
                .setName(comp.getName())
                .setHostUserId(comp.getHost().getUuid())
                .setGameId(comp.getGameId())
                .setGameName(comp.getGameName())
                .setStartTime(comp.getStartTime())
                .setEndTime(comp.getEndTime())
                .addAllCompetitorUuids(comp.getCompetitors().stream().map((user) -> {
                    // Impossible
                    if (user.getUuid() == null)
                        throw new IllegalStateException();
                    return user.getUuid();
                }).toList())
                .setState(comp.getState())
                .addAllWinConditions(comp.getWinConditions().stream().map(winCondition -> CompetitionAchievement
                        .newBuilder()
                        .setAchievementId(winCondition.getAchievementId())
                        .setAchievementName(winCondition.getName())
                        .setAchievementDescription(winCondition.getDescription())
                        .build())
                        .toList())
                .addAllPendingInvites(comp.getInvitations().stream().map(invitee -> invitee.getUserUuid()).toList());

        if (snapshot != null && hasSnapshot.contains(comp.getState()))
            partial.setSnapshot(modelToSnapshot(snapshot, requester));

        if (comp.getCancellationReason() != null)
            partial.setCancellationReason(comp.getCancellationReason());

        return partial.build();
    }

    // Converts a model snapshot to the grpc one: everyone's ranked progress, the
    // refresh time,
    // and the requester's own progress in your_progress (left unset if they aren't
    // in it).
    private static ds454.locomotive.generated.grpc.competition.CompetitionProgressSnapshot modelToSnapshot(
            ds454.locomotive.competition.model.CompetitionProgressSnapshot snapshot, String requester) {

        var usersProgress = snapshot.getProgress().stream()
                .map(userProgress -> UserCompetitionProgress.newBuilder()
                        .setUserUuid(userProgress.getUser().getUuid())
                        // Ties share a rank. Null only in data written before ranks existed.
                        .setRank(userProgress.getRank() == null ? 0 : userProgress.getRank())
                        .setProgressPercent(userProgress.getCompletionPercent())
                        // Already in display order: UserCompetitionProgress sorts its list.
                        .addAllAchievementProgress(userProgress.getProgress().stream()
                                .map(achievement -> {
                                    var achievementBuilder = UserCompetitionAchievement.newBuilder()
                                            .setAchievementId(achievement.getAchievementId())
                                            .setCompleted(achievement.isCompleted());

                                    if (achievement.getCompletionTime() != null)
                                        achievementBuilder.setCompletionTime(achievement.getCompletionTime());

                                    return achievementBuilder.build();
                                })
                                .toList())
                        .build())
                .toList();

        var builder = CompetitionProgressSnapshot
                .newBuilder()
                .setTimestamp(snapshot.getTimestamp())
                .addAllUsersProgress(usersProgress);

        for (var userProgress : usersProgress) {
            if (userProgress.getUserUuid().equals(requester)) {
                builder.setYourProgress(userProgress);
                break;
            }
        }

        return builder.build();
    }

    private boolean tryLock(UUID competitionId, String requester, String threadId) {
        var now = Instant.now().getEpochSecond();
        var documentsUpdated = compRepo.tryLock(competitionId, requester, now - competitionRefreshPeriodSeconds, now,
                threadId);

        return (documentsUpdated != 0);
    }
}
