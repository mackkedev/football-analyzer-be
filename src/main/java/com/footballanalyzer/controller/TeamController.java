package com.footballanalyzer.controller;

import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.model.dto.Dtos.MatchDto;
import com.footballanalyzer.repository.MatchRepository;
import com.footballanalyzer.repository.TeamRepository;
import com.footballanalyzer.service.DtoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/teams")
@RequiredArgsConstructor
public class TeamController {

    private final TeamRepository teamRepository;
    private final MatchRepository matchRepository;
    private final FootballDataConfig footballDataConfig;
    private final DtoMapper mapper;

    /** The team's latest played matches this season (all competitions we track), most recent first. */
    @GetMapping("/{id}/matches")
    public ResponseEntity<List<MatchDto>> getRecentMatches(@PathVariable Long id,
                                                           @RequestParam(defaultValue = "5") int limit) {
        if (!teamRepository.existsById(id)) return ResponseEntity.notFound().build();
        List<MatchDto> matches = matchRepository
                .findPlayedForTeam(id, footballDataConfig.seasonStart(),
                        PageRequest.of(0, Math.max(1, Math.min(limit, 60))))
                .stream()
                .map(mapper::toMatchDto)
                .toList();
        return ResponseEntity.ok(matches);
    }
}
