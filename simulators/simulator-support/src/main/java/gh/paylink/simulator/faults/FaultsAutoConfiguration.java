package gh.paylink.simulator.faults;

import java.util.Random;
import java.util.random.RandomGenerator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Fault injection for every simulator: the injector and its {@code /admin/faults} actuator endpoint. */
@AutoConfiguration
public class FaultsAutoConfiguration {

    public static final String SEED = "paylink.simulator.faults.seed";

    /**
     * Where faults draw their chances from; a test may supply its own to decide every draw.
     * {@link Random}, not {@code RandomGenerator.getDefault()}: that algorithm lives in the
     * {@code jdk.random} module, which JRE images such as eclipse-temurin:21-jre leave out, and
     * {@code Random} is safe to share between request threads.
     * <p>
     * {@value #SEED} (environment {@code PAYLINK_SIMULATOR_FAULTS_SEED}) fixes the sequence of draws, so two
     * load runs (#59) face the same faults in the same order. Which request gets which draw still depends
     * on timing.
     */
    @Bean
    @ConditionalOnMissingBean(name = "faultRandom")
    RandomGenerator faultRandom(Environment environment) {
        Long seed = environment.getProperty(SEED, Long.class);
        return seed == null ? new Random() : new Random(seed);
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
