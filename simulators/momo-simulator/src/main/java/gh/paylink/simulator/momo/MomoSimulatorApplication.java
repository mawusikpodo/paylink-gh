package gh.paylink.simulator.momo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A mobile-money rail for PayLink's tests (#50): collections and disbursements that settle a little
 * later, a signed webhook with each result, and faults switched on at runtime.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class MomoSimulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(MomoSimulatorApplication.class, args);
    }
}
