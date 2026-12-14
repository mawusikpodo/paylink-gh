package gh.paylink.simulator.faults;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.random.RandomGenerator;
import java.util.stream.DoubleStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class FaultsAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FaultsAutoConfiguration.class));

    @Test
    void theSameSeedDrawsTheSameSequence() {
        List<List<Double>> runs = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            runner.withPropertyValues(FaultsAutoConfiguration.SEED + "=59").run(context ->
                    runs.add(draws(context.getBean("faultRandom", RandomGenerator.class))));
        }

        assertThat(runs.get(0)).isEqualTo(runs.get(1));
    }

    @Test
    void withoutASeedEachStartDrawsDifferently() {
        List<List<Double>> runs = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            runner.run(context -> runs.add(draws(context.getBean("faultRandom", RandomGenerator.class))));
        }

        assertThat(runs.get(0)).isNotEqualTo(runs.get(1));
    }

    private static List<Double> draws(RandomGenerator random) {
        return DoubleStream.generate(random::nextDouble).limit(5).boxed().toList();
    }
}
