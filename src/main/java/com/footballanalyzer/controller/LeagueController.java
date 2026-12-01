package com.footballanalyzer.controller;

import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.model.dto.Dtos.LeagueDto;
import com.footballanalyzer.model.dto.Dtos.TeamFormDto;
import com.footballanalyzer.repository.LeagueRepository;
import com.footballanalyzer.repository.TeamFormRepository;
import com.footballanalyzer.service.DtoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/leagues")
@RequiredArgsConstructor
public class LeagueController {

    private final LeagueRepository leagueRepository;
    private final DtoMapper mapper;
    private final TeamFormRepository teamFormRepository;
    private final FootballDataConfig footballDataConfig;
    private final com.footballanalyzer.repository.MatchRepository matchRepository;

    @GetMapping
    public ResponseEntity<List<LeagueDto>> getAllLeagues() {
        List<LeagueDto> leagues = leagueRepository.findAllByOrderByNameAsc().stream()
                .map(mapper::toLeagueDto)
                .toList();
        return ResponseEntity.ok(leagues);
    }

    @GetMapping("/{id}")
    public ResponseEntity<LeagueDto> getLeague(@PathVariable Long id) {
        return leagueRepository.findById(id)
                .map(mapper::toLeagueDto)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** League table for the current season, from the last "sync team form". Empty until that has run. */
    @GetMapping("/{id}/table")
    public ResponseEntity<List<TeamFormDto>> getTable(@PathVariable Long id) {
        if (!leagueRepository.existsById(id)) return ResponseEntity.notFound().build();
        List<TeamFormDto> table = teamFormRepository
                .findByLeagueIdAndSeasonOrderByLeaguePositionAsc(id, footballDataConfig.getCurrentSeason()).stream()
                .map(mapper::toTeamFormDto)
                .toList();
        return ResponseEntity.ok(table);
    }

    /** This season's played matches in the league, most recent first. */
    @GetMapping("/{id}/results")
    public ResponseEntity<List<com.footballanalyzer.model.dto.Dtos.MatchDto>> getResults(
            @PathVariable Long id, @RequestParam(defaultValue = "30") int limit) {
        if (!leagueRepository.existsById(id)) return ResponseEntity.notFound().build();
        List<com.footballanalyzer.model.dto.Dtos.MatchDto> results = matchRepository
                .findPlayedInLeague(id, footballDataConfig.seasonStart(),
                        org.springframework.data.domain.PageRequest.of(0, Math.max(1, Math.min(limit, 400))))
                .stream()
                .map(mapper::toMatchDto)
                .toList();
        return ResponseEntity.ok(results);
    }
}
