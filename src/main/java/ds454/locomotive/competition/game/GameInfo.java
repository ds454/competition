package ds454.locomotive.competition.game;

import java.util.Map;

import ds454.locomotive.competition.model.GameAchievement;

/**
 * A game and every achievement it has.
 *
 * @param appId        Steam app id
 * @param name         Display name of the game
 * @param achievements Every achievement in the game, keyed by its game specific
 *                     achievement id. Unmodifiable.
 */
public record GameInfo(long appId, String name, Map<String, GameAchievement> achievements) {

    public GameInfo {
        achievements = Map.copyOf(achievements);
    }
}
