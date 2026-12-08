package ds454.locomotive.competition.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;
import org.springframework.stereotype.Repository;

import ds454.locomotive.competition.model.Competition;
import ds454.locomotive.competition.model.CompetitionProgressSnapshot;
import ds454.locomotive.competition.model.User;
import ds454.locomotive.generated.grpc.competition.CompetitionState;

@Repository
public interface CompetitionRepository extends MongoRepository<Competition, UUID> {

    String justShortCompetitionFields = "{ 'name': 1, 'gameName': 1, 'startTime': 1, 'endTime': 1, 'state': 1, 'winConditions': 1 }";
    String justCompetitionProgressSnapshot = "{ 'snapshot': 1 }";
    String allButCompetitionProgressSnapshot = "{ 'snapshot': 0 }";
    String justStateField = "{ 'state': 1 }";

    @Query(fields = justShortCompetitionFields)
    List<Competition> findByCompetitorsUuid(String userUuid);

    @Query(value = "{ 'uuid': ?0, 'competitors.uuid': ?1, 'state': 'RUNNING', 'lock.acquiredTime': { $lt: ?2 } }")
    @Update("{ $set: { 'lock.acquiredTime': ?3, 'lock.threadId': ?4 } }")
    long tryLock(UUID uuid, String requester, long expiredBefore, long now, String token);

    @Query(value = "{ 'uuid': ?0, 'competitors.uuid': ?1 }", fields = justCompetitionProgressSnapshot)
    Optional<Competition> getCompetitionProgressSnapshot(UUID uuid, String requester);

    @Query(value = "{ 'uuid': ?0, 'competitors.uuid': ?1 }", fields = allButCompetitionProgressSnapshot)
    Optional<Competition> getCompetitionWithoutSnapshot(UUID uuid, String requester);

    @Query(value = "{ 'uuid': ?0, 'competitors.uuid': ?1, 'lock.threadId': ?2, 'state': 'RUNNING' }")
    @Update("{ $set: { 'snapshot': ?3 } }")
    long updateCompetitionSnapshot(UUID uuid, String requester, String threadId, CompetitionProgressSnapshot snapshot);

    // Returns full competition
    @Query(value = "{ 'uuid': ?0, 'competitors.uuid': ?1 }")
    Optional<Competition> findByUuid(UUID uuid, String requester);

    // Just returns the competition state field
    @Query(value = "{ 'uuid': ?0, $or: [ { 'invitations.userUuid': ?1 }, { 'competitors.uuid': ?1 } ] }", fields = justStateField)
    Optional<Competition> getCompetitionState(UUID competitionId, String requester);

    // Returns fields for ShortCompetition
    @Query(value = "{ 'invitations.userUuid': { $eq: ?0 } }", fields = justShortCompetitionFields)
    List<Competition> getInvitations(String userUuid);

    @Query(value = "{ 'uuid': ?0, 'state': { $in: [ 'NOT_STARTED' ] } }")
    @Update("{ $pull: {'invitations': {'userUuid': ?1} } }")
    long declineCompetitionInvitation(UUID competitionId, String inviteeUuid);

    // Only matches if the invitee isn't already a competitor, so nobody can be in
    // competitors twice (e.g. a host who invited themselves).
    @Query(value = "{ 'uuid': ?0, 'invitations.userUuid': { $eq: ?1 }, 'competitors.uuid': { $ne: ?1 }, 'state': { $in: [ 'NOT_STARTED' ] } }")
    @Update("{ $pull: { 'invitations': {'userUuid': ?1}}, $push: {'competitors': {'uuid': ?1, 'steamid': ?2 } }}")
    long acceptCompetitionInvitation(UUID competitionId, String inviteeUuid, String inviteeSteamid);

    @Query(value = "{ 'uuid':?0, 'state': { $in: ?1 } }")
    @Update("{ $set: { 'state': ?2, 'cancellationReason': ?3} }")
    long cancelCompetition(UUID competitionId, Collection<CompetitionState> cancellableStates, CompetitionState cancel,
            String reason);

    // Every competition the user is hosting, competing in, or invited to
    @Query(value = "{ $or: [ { 'competitors.uuid': ?0 }, { 'invitations.userUuid': ?0 }, { 'host.uuid': ?0 } ] }", fields = "{ 'lock': 0 }")
    List<Competition> findCompetitionsInvolvingUser(String userUuid);

    // Removes the user and swaps in the new host and snapshot. The lock gets a new
    // token so a refresh already in flight can't write the old snapshot back, and
    // acquiredTime 0 lets the next request refresh right away.
    @Query(value = "{ 'uuid': ?0 }")
    @Update("{ $pull: { 'competitors': { 'uuid': ?1 }, 'invitations': { 'userUuid': ?1 } }, $set: { 'host': ?2, 'snapshot': ?3, 'lock.threadId': ?4, 'lock.acquiredTime': ?5 } }")
    long removeUserFromCompetition(UUID competitionId, String userUuid, User newHost,
            CompetitionProgressSnapshot snapshot, String lockToken, long lockAcquiredTime);

    // Same as removeUserFromCompetition, and cancels the competition, but only
    // while it's still in a cancellable state.
    @Query(value = "{ 'uuid': ?0, 'state': { $in: ?6 } }")
    @Update("{ $pull: { 'competitors': { 'uuid': ?1 }, 'invitations': { 'userUuid': ?1 } }, $set: { 'host': ?2, 'snapshot': ?3, 'lock.threadId': ?4, 'lock.acquiredTime': ?5, 'state': ?7, 'cancellationReason': ?8 } }")
    long removeUserAndCancel(UUID competitionId, String userUuid, User newHost,
            CompetitionProgressSnapshot snapshot, String lockToken, long lockAcquiredTime,
            Collection<CompetitionState> cancellableStates, CompetitionState cancel, String reason);
}