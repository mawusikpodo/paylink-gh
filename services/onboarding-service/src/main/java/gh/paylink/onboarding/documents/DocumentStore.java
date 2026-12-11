package gh.paylink.onboarding.documents;

import java.util.UUID;

/** KYC files (selfies). The database keeps only the key this returns. MinIO replaces the local store in Phase 7. */
public interface DocumentStore {

    /** @return the key to read it back with */
    String put(UUID signupId, String kind, String extension, byte[] content);

    byte[] get(String key);
}
