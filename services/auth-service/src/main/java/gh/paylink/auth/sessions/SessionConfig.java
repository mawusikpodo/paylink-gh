package gh.paylink.auth.sessions;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;

/**
 * The login's HTTP sessions in Redis (#147, docs/design/login-sessions.md). Spring Boot sets up
 * Spring Session from {@code spring.session.*}; this adds what PayLink decided on top.
 */
@Configuration(proxyBeanMethods = false)
public class SessionConfig {

    /** Spring Session's serializer for session attributes, by the bean name it looks for. */
    @Bean("springSessionDefaultRedisSerializer")
    RedisSerializer<Object> springSessionDefaultRedisSerializer() {
        return new ForgivingSessionSerializer(SessionConfig.class.getClassLoader());
    }

    /** Outside Spring Session's own filter, so it sees the failures that filter throws. */
    @Bean
    FilterRegistrationBean<SessionStoreUnavailableFilter> sessionStoreUnavailableFilter() {
        FilterRegistrationBean<SessionStoreUnavailableFilter> registration =
                new FilterRegistrationBean<>(new SessionStoreUnavailableFilter());
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER - 1);
        return registration;
    }
}
