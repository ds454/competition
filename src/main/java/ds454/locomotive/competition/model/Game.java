package ds454.locomotive.competition.model;

import java.util.List;
import java.util.Set;

import lombok.Getter;

@Getter
public class Game {
    private String app_id;
    private String name;

    private Set<GameAchievement> achievements;
    private List<UserCompetitionProgress> rankings;
}
