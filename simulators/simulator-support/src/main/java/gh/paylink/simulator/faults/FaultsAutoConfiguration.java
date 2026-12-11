package gh.paylink.simulator.faults;

import java.util.random.RandomGenerator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** Fault injection for every simulator: the injector and its {@code /admin/faults} actuator endpoint. */
@AutoConfiguration
public class FaultsAutoConfiguration {

    /** Where faults draw their chances from; a test may supply its own to decide every draw. */
    @Bean
    @ConditionalOnMissingBean(name = "faultRandom")
    RandomGenerator faultRandom() {
        return RandomGenerator.getDefault();
    }

    @Bean
    @ConditionalOnMissingBean
    FaultInjector faultInjector(RandomGenerator faultRandom) {
        return new FaultInjector(faultRandom);
    }

    @Bean
    @ConditionalOnMissingBean
    FaultsEndpoint faultsEndpoint(FaultInjector faultInjector) {
        return new FaultsEndpoint(faultInjector);
    }
}
