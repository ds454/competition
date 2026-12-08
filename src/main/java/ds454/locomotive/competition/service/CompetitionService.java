package ds454.locomotive.competition.service;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import ds454.locomotive.competition.grpc.CompManagedChannel;
import ds454.locomotive.competition.model.Competition;
import ds454.locomotive.competition.model.CompetitionInvitation;
import ds454.locomotive.competition.model.User;
import ds454.locomotive.competition.repository.CompetitionRepository;
import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.AchievementFromSteam;
import ds454.locomotive.generated.grpc.GetAchievementsForGameAppIdRequest;
import ds454.locomotive.generated.grpc.GetAchievementsForGameAppIdResponse;
import ds454.locomotive.generated.grpc.GetGamesFromGameAppIdsRequest;
import ds454.locomotive.generated.grpc.GetGamesFromGameAppIdsResponse;
import ds454.locomotive.generated.grpc.SteamServiceGrpc;
import ds454.locomotive.generated.grpc.competition.*;
import ds454.locomotive.generated.grpc.problem.Problem;
import ds454.locomotive.generated.grpc.problem.ProblemType;
import ds454.locomotive.generated.grpc.problem.ProblemsList;

@Service
public class CompetitionService {
    private static final Logger log = LoggerFactory.getLogger(CompetitionService.class);

    // Future stub: each call returns immediately with a future, so several calls
    // can be in flight at once.
    private static final SteamServiceGrpc.SteamServiceFutureStub steamServiceAsync = SteamServiceGrpc
            .newFutureStub(CompManagedChannel.ToSteamService.getManagedChannel());

    // How long to wait on a single steam service call before giving up.
    private static final long steamDeadlineSec = Long.valueOf(System.getenv("STEAM_SERVICE_TIMEOUT_S"));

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

    private final CompetitionRepository compRepo;

    public CompetitionService(CompetitionRepository compRepo) {
        this.compRepo = compRepo;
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

        log.debug("Loading game information from steam service...");
        long appId;
        try {
            appId = Long.parseLong(request.getGameId());
        } catch (NumberFormatException e) {
            return new Result.Failure<>(ProblemsList.newBuilder()
                    .addProblems(makeInvalidInput("game_id", "Game id must be a steam app id")).build());
        }

        var gameFuture = steamServiceAsync
                .withDeadlineAfter(steamDeadlineSec, TimeUnit.SECONDS)
                .getGamesFromGameAppIds(GetGamesFromGameAppIdsRequest.newBuilder().addAppIds(appId).build());
        var achievementsFuture = steamServiceAsync
                .withDeadlineAfter(steamDeadlineSec, TimeUnit.SECONDS)
                .getAchievementsForGameAppId(GetAchievementsForGameAppIdRequest.newBuilder().setAppId(appId).build());

        GetGamesFromGameAppIdsResponse gameResponse;
        GetAchievementsForGameAppIdResponse achievementsResponse;
        try {
            gameResponse = gameFuture.get();
            achievementsResponse = achievementsFuture.get();
        } catch (InterruptedException | ExecutionException e) {
            if (e instanceof InterruptedException)
                Thread.currentThread().interrupt();
            log.error("Call to steam service failed", e instanceof ExecutionException ? e.getCause() : e);

            // Shut all the calls down
            gameFuture.cancel(true);
            achievementsFuture.cancel(true);

            return new Result.Failure<>(ProblemsList.newBuilder()
                    .addProblems(Problem.newBuilder().setProblem(ProblemType.UnableToConnectToSteam)
                            .setMessage("Unable to load the game from steam"))
                    .build());
        }

        if (gameResponse.getGamesCount() == 0) {
            return new Result.Failure<>(ProblemsList.newBuilder()
                    .addProblems(makeInvalidInput("game_id", "Incompatible game")).build());
        }
        var gameName = gameResponse.getGames(0).getName();
        if (achievementsResponse.hasProblem()) {
            return new Result.Failure<>(ProblemsList.newBuilder()
                    .addProblems(achievementsResponse.getProblem()).build());
        }

        // Map game specific achievement ids to achivement data from steam
        Map<String, AchievementFromSteam> steamAchievements = new HashMap<>(
                achievementsResponse.getAchievments().getAchievementFromSteamCount());
        for (var achievementFromSteam : achievementsResponse.getAchievments().getAchievementFromSteamList())
            steamAchievements.put(achievementFromSteam.getAchievementName(), achievementFromSteam);

        log.debug("Done");

        // Only the requested achievements become win conditions. Report every unknown
        // id at once.
        // Duplicate ids are dropped first so each unknown id is only reported once.
        var problems = ProblemsList.newBuilder();
        var winConditions = new HashSet<ds454.locomotive.competition.model.GameAchievement>();
        for (String achievementId : request.getWinConditionsList().stream().distinct().toList()) {
            var steamAchievement = steamAchievements.get(achievementId);
            if (steamAchievement == null) {
                problems.addProblems(makeInvalidInput("win_conditions",
                        "This game does not have an achievement with id " + achievementId));
            } else {
                winConditions.add(new ds454.locomotive.competition.model.GameAchievement(
                        steamAchievement.getAchievementName(),
                        steamAchievement.getAchievementDisplayName(),
                        steamAchievement.getDescription()));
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
                gameName,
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

    public Result<ds454.locomotive.generated.grpc.competition.CompetitionProgressSnapshot, Problem> getCompetitionProgress(
            String uuid,
            String requester) {
        var compId = UUID.fromString(uuid);
        var threadId = UUID.randomUUID().toString();
        var hasRefreshLock = tryLock(UUID.fromString(uuid), requester, threadId);

        // Someone else is refreshing the data, just return the current data
        if (!hasRefreshLock) {
            var fromRepo = compRepo.getCompetitionProgressSnapshot(compId, requester);
            if (fromRepo.isEmpty())
                return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist)
                        .setMessage("Competition does not exist").build());

            return new Result.Success<>(modelToSnapshot(fromRepo.get().getSnapshot(), requester));
        }

        // We need to refresh the data
        var fromRepo = compRepo.getCompetitionWithoutSnapshot(compId, requester);
        if (fromRepo.isEmpty())
            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist)
                    .setMessage("Competition does not exist").build());
        var result = CompetitionProgressRefresher.getCompetitionProgressSnapshot(fromRepo.get());

        ds454.locomotive.competition.model.CompetitionProgressSnapshot newSnapshot;
        switch (result) {
            case Result.Success(ds454.locomotive.competition.model.CompetitionProgressSnapshot s) -> {
                // The repo query takes care of making sure this is the most up to date version
                // by using the thread id
                compRepo.updateCompetitionSnapshot(compId, requester, threadId, s);
                newSnapshot = s;
            }
            case Result.Failure(Problem f) -> {
                return new Result.Failure<>(f);
            }
        }

        return new Result.Success<>(modelToSnapshot(newSnapshot, requester));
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
        var repoComp = compRepo.getCompetitionState(UUID.fromString(competitionId), requesterUuid);

        if (repoComp.isEmpty()) {
            log.debug("Either the competition {} does not exist, or user {} is not able to see it.", competitionId,
                    requesterUuid);
            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.InsufficientPermissions)
                    .setMessage("Competition does not exist").build());
        }

        return new Result.Success<>(repoComp.get().getState());
    }

    public Result<List<String>, Problem> getPendingInvitationsForCompetition(String requesterUuid,
            GetCompetitionPendingInvitationsRequest request) {

        // Make sure the competition exists
        var repoCompetition = compRepo.findById(UUID.fromString(request.getCompetitionId()));
        if (repoCompetition.isEmpty()) {
            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist)
                    .setField("competition_uuid").setMessage("This competition does not exist").build());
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

        var grpcCompetitions = competitions.stream().map(CompetitionService::modelToShortCompetition).toList();

        return grpcCompetitions;
    }

    public Optional<Problem> handleCompetitionInvitation(
            String competitionId, String inviteeUuid, String inviteeSteamid, HandleCompetitionAction action) {

        var now = Instant.now().getEpochSecond();

        // Get the competition
        var repoCompetition = compRepo.findById(UUID.fromString(competitionId));
        if (repoCompetition.isEmpty()) {
            log.debug("Competition {} does not exist", competitionId);
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist).build());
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
                documentsUpdated = compRepo.acceptCompetitionInvitation(UUID.fromString(competitionId), inviteeUuid,
                        inviteeSteamid);
                break;

            // If we decline the invitation, just remove the user from the invitations
            // array.
            case Decline:
                documentsUpdated = compRepo.declineCompetitionInvitation(UUID.fromString(competitionId), inviteeUuid);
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
        UUID uuid;
        try {
            uuid = UUID.fromString(competitionId);
        } catch (Exception ignore) {
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.ServerError).build());
        }
        var repoComp = compRepo.findById(uuid);
        if (repoComp.isEmpty()) {
            log.debug("Competition {} does not exist", competitionId);
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.CompetitionDoesNotExist).build());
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
            log.debug("Unable to cancel competition {} when we thought we could");
            return Optional.of(Problem.newBuilder().setProblem(ProblemType.ServerError)
                    .setMessage("Unable to cancel competition").build());
        }

        return Optional.empty();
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
                .addAllPendingInvites(comp.getInvitations().stream().map(invitee -> invitee.getUserUuid()).toList())
                .setSnapshot(extractCompetitionProgressSnapshot(comp, requester));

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

    // The competition's stored snapshot as the requester sees it.
    private static ds454.locomotive.generated.grpc.competition.CompetitionProgressSnapshot extractCompetitionProgressSnapshot(
            ds454.locomotive.competition.model.Competition comp, String requester) {
        return modelToSnapshot(comp.getSnapshot(), requester);
    }

    private boolean tryLock(UUID competitionId, String requester, String threadId) {
        var now = Instant.now().getEpochSecond();
        var documentsUpdated = compRepo.tryLock(competitionId, requester, now - competitionRefreshPeriodSeconds, now,
                threadId);

        return (documentsUpdated != 0);
    }
}
