package ds454.locomotive.competition.model;

import lombok.Getter;

@Getter
public class UserAchievement extends Achievement {

    private boolean completed;

    // Epoch seconds when the achievement was completed, null if not completed.
    private Long completionTime;

    protected UserAchievement() {
    }

    public UserAchievement(String id, boolean completed, Long completionTime) {
        super(id);
        this.completed = completed;
        this.completionTime = completionTime;
    }

    public UserAchievement(Achievement achievement, boolean completed, Long completionTime) {
        this(achievement.getAchievementId(), completed, completionTime);
    }
}
