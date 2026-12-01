package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.Match;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface MatchRepository extends JpaRepository<Match, Long> {

    Optional<Match> findByApiFixtureId(Integer apiFixtureId);

    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.league " +
           "WHERE m.kickoffTime BETWEEN :start AND :end " +
           "ORDER BY m.league.name, m.kickoffTime")
    List<Match> findWeekendMatches(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.league " +
           "WHERE m.kickoffTime BETWEEN :start AND :end " +
           "AND m.league.id = :leagueId " +
           "ORDER BY m.kickoffTime")
    List<Match> findWeekendMatchesByLeague(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("leagueId") Long leagueId);

    List<Match> findByGameweekId(Long gameweekId);

    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "WHERE m.status = 'FINISHED' " +
           "AND m.result IS NULL " +
           "ORDER BY m.kickoffTime")
    List<Match> findFinishedWithoutResult();

    /**
     * Matches that have kicked off but have no result yet, whatever their stored status. The fixture sync only
     * inserts new matches, so a stored status stays SCHEDULED after the match is played.
     */
    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.league " +
           "WHERE m.kickoffTime < :now " +
           "AND m.result IS NULL " +
           "AND m.status <> 'CANCELLED' " +
           "ORDER BY m.kickoffTime")
    List<Match> findStartedWithoutResult(@Param("now") LocalDateTime now);

    /** Played matches (with result) in a league since a date, most recent first. */
    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.result " +
           "LEFT JOIN FETCH m.gameweek " +
           "WHERE m.league.id = :leagueId AND m.kickoffTime >= :since " +
           "ORDER BY m.kickoffTime DESC")
    List<Match> findPlayedInLeague(@Param("leagueId") Long leagueId, @Param("since") LocalDateTime since,
                                   org.springframework.data.domain.Pageable page);

    /** Played matches (with result) of one team since a date, most recent first. */
    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.result " +
           "JOIN FETCH m.league " +
           "WHERE (m.homeTeam.id = :teamId OR m.awayTeam.id = :teamId) AND m.kickoffTime >= :since " +
           "ORDER BY m.kickoffTime DESC")
    List<Match> findPlayedForTeam(@Param("teamId") Long teamId, @Param("since") LocalDateTime since,
                                  org.springframework.data.domain.Pageable page);

    /** Played meetings (with result) of two teams, either venue, all stored seasons, most recent first. */
    @Query("SELECT m FROM Match m " +
           "JOIN FETCH m.homeTeam " +
           "JOIN FETCH m.awayTeam " +
           "JOIN FETCH m.result " +
           "WHERE (m.homeTeam.id = :teamA AND m.awayTeam.id = :teamB) " +
           "   OR (m.homeTeam.id = :teamB AND m.awayTeam.id = :teamA) " +
           "ORDER BY m.kickoffTime DESC")
    List<Match> findMeetings(@Param("teamA") Long teamA, @Param("teamB") Long teamB,
                             org.springframework.data.domain.Pageable page);

    @Query("SELECT m FROM Match m " +
           "WHERE m.analysis IS NULL " +
           "AND m.kickoffTime BETWEEN :start AND :end")
    List<Match> findScheduledWithoutAnalysis(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    @Query("SELECT m FROM Match m " +
           "WHERE (m.homeTeam.id = :teamId OR m.awayTeam.id = :teamId) " +
           "AND m.status = 'FINISHED' " +
           "AND m.league.id = :leagueId " +
           "ORDER BY m.kickoffTime DESC")
    List<Match> findRecentMatchesByTeam(
            @Param("teamId") Long teamId,
            @Param("leagueId") Long leagueId);
}
