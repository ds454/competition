package ds454.locomotive.competition.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import lombok.Getter;
import lombok.Setter;

@Getter
public class UserCompetitionProgress implements Comparable<UserCompetitionProgress> {
    private User user;

    @Setter
    private Integer rank;

    private Float completionPercent;

    private List<UserAchievement> progress = new ArrayList<>();

    private Long mostRecentAchievementCompletionTime;

    protected UserCompetitionProgress() {
    }

    public UserCompetitionProgress(User user, Collection<UserAchievement> progress, Integer rank) {
        this.user = new User(user);
        this.mostRecentAchievementCompletionTime = 0L;

        var achieved = 0;
        for (UserAchievement ach : progress) {
            if (ach.isCompleted()) {
                achieved++;
                if (ach.getCompletionTime() > mostRecentAchievementCompletionTime) {
                    mostRecentAchievementCompletionTime = ach.getCompletionTime();
                }
            }
        }

        // Need to cast for floating point division
        if (progress.size() == 0) this.completionPercent = 0f;
        else this.completionPercent = (float)achieved / (float)progress.size();

        this.progress.addAll(progress);
        Collections.sort(this.progress);

        this.rank = rank;
    }

    public UserCompetitionProgress(UserCompetitionProgress other) {
        this.user = new User(other.user);
        this.rank = other.rank;
        this.completionPercent = other.completionPercent;
        this.progress.addAll(other.progress);
        this.mostRecentAchievementCompletionTime = other.mostRecentAchievementCompletionTime;
    }

    // Compare by progress percent, then by who got their completed achievements completed first.
    @Override
    public int compareTo(UserCompetitionProgress o) {

        // First check who has the most completed achievements
        var progressCompare = Float.compare(o.completionPercent, this.completionPercent);
        if (progressCompare != 0) return progressCompare;

        // If they have the same number of completed achievements, check who completed theirs earlier
        var mostRecentAchievementCompletionTimeCompare = Long.compare(this.mostRecentAchievementCompletionTime, o.mostRecentAchievementCompletionTime);
        if (mostRecentAchievementCompletionTimeCompare != 0) return mostRecentAchievementCompletionTimeCompare;

        // If both are the same, they are equal.
        return 0;
    }
}
