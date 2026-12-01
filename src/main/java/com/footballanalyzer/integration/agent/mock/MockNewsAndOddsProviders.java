package com.footballanalyzer.integration.agent.mock;

import com.footballanalyzer.integration.agent.AgentProviders.OddsProvider;
import com.footballanalyzer.integration.agent.AgentProviders.OddsValue;
import com.footballanalyzer.integration.agent.AgentProviders.TeamFormInfo;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNews;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNewsProvider;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.Optional;

/** Odds and team news for the example round ('mock' profile). */
@Configuration
@Profile("mock")
public class MockNewsAndOddsProviders {

    @Bean
    public OddsProvider mockOddsProvider() {
        return (StryktipsetDraw draw, StryktipsetEvent event) -> {
            int i = event.getEventNumber() - 1;
            if (i < 0 || i >= MockRoundData.MATCHES.size()) return Optional.empty();
            double[] o = MockRoundData.MATCHES.get(i).odds();
            return Optional.of(new OddsValue(o[0], o[1], o[2], "MOCK"));
        };
    }

    @Bean
    public TeamNewsProvider mockTeamNewsProvider() {
        return new TeamNewsProvider() {
            @Override
            public TeamNews news(String team) {
                TeamNews news = MockRoundData.NEWS.get(team);
                return news != null ? news : TeamNews.unknown(team, "Inga nyheter hittades för laget (exempeldata).");
            }

            @Override
            public TeamFormInfo form(String team) {
                TeamFormInfo form = MockRoundData.FORM.get(team);
                return form != null ? form : TeamFormInfo.unknown(team, "Ingen formdata för laget (exempeldata).");
            }
        };
    }
}
