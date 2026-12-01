package com.footballanalyzer.integration.agent.mock;

import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.repository.StreckSnapshotRepository;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.LocalTime;

/** Example rounds ('mock' profile): Stryktipset closing Saturday 15.59, Europatipset's weekend round Sunday 14.59. */
@Configuration
@Profile("mock")
public class MockProviders {

    @Bean
    public StryktipsetProvider mockStryktipsetProvider(StryktipsetDrawRepository drawRepository,
                                                       StryktipsetEventRepository eventRepository,
                                                       StryktipsetPayoutRepository payoutRepository,
                                                       StreckSnapshotRepository streckSnapshotRepository) {
        return new MockStryktipsetProvider(MockRoundData.PRODUCT, 4981, 0, LocalTime.of(15, 59),
                drawRepository, eventRepository, payoutRepository, streckSnapshotRepository);
    }

    @Bean
    public StryktipsetProvider mockEuropatipsetProvider(StryktipsetDrawRepository drawRepository,
                                                        StryktipsetEventRepository eventRepository,
                                                        StryktipsetPayoutRepository payoutRepository,
                                                        StreckSnapshotRepository streckSnapshotRepository) {
        return new MockStryktipsetProvider(MockRoundData.EUROPA_PRODUCT, 2629, 1, LocalTime.of(14, 59),
                drawRepository, eventRepository, payoutRepository, streckSnapshotRepository);
    }
}
