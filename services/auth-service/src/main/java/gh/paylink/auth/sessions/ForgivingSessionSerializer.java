package gh.paylink.auth.sessions;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

/**
 * Java serialization, as Spring Session does by default, except that an attribute it can't read is
 * left out rather than failing the request. Spring Security changes its classes' serial version
 * with each minor release, so after an upgrade the sessions written before it no longer read: the
 * person logs in again instead of getting a 500.
 */
final class ForgivingSessionSerializer implements RedisSerializer<Object> {

    private static final Logger log = LoggerFactory.getLogger(ForgivingSessionSerializer.class);

    private final JdkSerializationRedisSerializer delegate;

    ForgivingSessionSerializer(ClassLoader classLoader) {
        this.delegate = new JdkSerializationRedisSerializer(classLoader);
    }

    @Override
    public byte[] serialize(Object value) {
        return delegate.serialize(value);
    }

    @Override
    public Object deserialize(byte[] bytes) {
        try {
            return delegate.deserialize(bytes);
        } catch (SerializationException e) {
            log.info("A session attribute could not be read and is dropped (written by another version?): {}",
                    rootMessage(e));
            return null;
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.toString();
    }
}
