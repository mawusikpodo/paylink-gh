package gh.paylink.simulator.momo.config;

import java.time.Clock;
import java.util.random.RandomGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ClockConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Where faults draw their chances from; tests replace it to decide every draw. */
    @Bean
    RandomGenerator faultRandom() {
        return RandomGenerator.getDefault();
    }
}
