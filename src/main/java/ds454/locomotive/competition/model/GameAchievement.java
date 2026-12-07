package ds454.locomotive.competition.model;

import lombok.Getter;

@Getter
public class GameAchievement extends Achievement {
    private String name;
    private String description;

    protected GameAchievement() {
    }

    public GameAchievement(String achievementId, String name, String description) {
        super(achievementId);
        this.name = name;
        this.description = description;
    }

    public GameAchievement(Achievement achievement, String name, String description) {
        super(achievement.getAchievementId());
        this.name = name;
        this.description = description;
    }
}
