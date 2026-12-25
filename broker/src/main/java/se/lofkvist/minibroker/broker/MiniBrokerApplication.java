package se.lofkvist.minibroker.broker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Entry point. The broker's beans are declared in BrokerConfiguration; Spring Boot
// adds the DataSource, Flyway and the web server from application.properties.
@SpringBootApplication
public class MiniBrokerApplication {

    public static void main(String[] args) {
        SpringApplication.run(MiniBrokerApplication.class, args);
    }
}
