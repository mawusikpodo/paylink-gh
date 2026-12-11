package gh.paylink.simulator.ghipss;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * An interbank rail for PayLink's tests (#51): name enquiry on a few made-up banks, and transfers that
 * settle a little later and are followed by status queries. Faults are switched on at runtime.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class GhipssSimulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(GhipssSimulatorApplication.class, args);
    }
}
