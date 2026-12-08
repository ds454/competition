package ds454.locomotive.competition.game;

import ds454.locomotive.competition.util.Result;
import ds454.locomotive.generated.grpc.problem.Problem;

/**
 * Facts about a game that don't change once it's published: its name and its
 * achievements. Callers may cache what this returns.
 *
 * Steam is the only source for now (SteamGameCatalog). The plan is to read this
 * from the game service later, by adding another implementation.
 *
 * Player progress is not part of this: it changes all the time and stays with
 * the progress refresher.
 */
public interface GameCatalog {

    /**
     * Loads a game by its steam app id.
     *
     * Fails with a problem if the game doesn't exist or isn't supported
     * (InvalidInput on field "game_id"), or if the source couldn't be reached.
     */
    Result<GameInfo, Problem> getGame(long appId);
}
