package ds454.locomotive.competition.game;

import java.util.HashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import ds454.locomotive.competition.grpc.CompManagedChannel;
import ds454.locomotive.competition.model.GameAchievement;
import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.GetAchievementsForGameAppIdRequest;
import ds454.locomotive.generated.grpc.GetAchievementsForGameAppIdResponse;
import ds454.locomotive.generated.grpc.GetGamesFromGameAppIdsRequest;
import ds454.locomotive.generated.grpc.GetGamesFromGameAppIdsResponse;
import ds454.locomotive.generated.grpc.SteamServiceGrpc;
import ds454.locomotive.generated.grpc.problem.Problem;
import ds454.locomotive.generated.grpc.problem.ProblemType;

/**
 * GameCatalog backed by the steam service. Asks steam every time: no caching
 * yet.
 */
@Component
public class SteamGameCatalog implements GameCatalog {
    private static final Logger log = LoggerFactory.getLogger(SteamGameCatalog.class);

    // Future stub: each call returns immediately with a future, so several calls
    // can be in flight at once.
    private static final SteamServiceGrpc.SteamServiceFutureStub steamServiceAsync = SteamServiceGrpc
            .newFutureStub(CompManagedChannel.ToSteamService.getManagedChannel());

    // How long to wait on a single steam service call before giving up.
    private static final long steamDeadlineSec = Long.valueOf(System.getenv("STEAM_SERVICE_TIMEOUT_S"));

    @Override
    public Result<GameInfo, Problem> getGame(long appId) {
        log.debug("Loading game {} from steam service...", appId);

        // The game and its achievements come from separate calls, so make both at once.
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

            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.UnableToConnectToSteam)
                    .setMessage("Unable to load the game from steam").build());
        }

        if (gameResponse.getGamesCount() == 0) {
            return new Result.Failure<>(Problem.newBuilder().setProblem(ProblemType.InvalidInput)
                    .setField("game_id").setMessage("Incompatible game").build());
        }
        if (achievementsResponse.hasProblem()) {
            return new Result.Failure<>(achievementsResponse.getProblem());
        }

        // Map game specific achievement ids to the achievement's details
        var achievementList = achievementsResponse.getAchievments().getAchievementFromSteamList();
        var achievements = new HashMap<String, GameAchievement>(achievementList.size());
        for (var fromSteam : achievementList)
            achievements.put(fromSteam.getAchievementName(), new GameAchievement(
                    fromSteam.getAchievementName(),
                    fromSteam.getAchievementDisplayName(),
                    fromSteam.getDescription()));

        log.debug("Loaded game {} with {} achievements", appId, achievements.size());
        return new Result.Success<>(new GameInfo(appId, gameResponse.getGames(0).getName(), achievements));
    }
}
