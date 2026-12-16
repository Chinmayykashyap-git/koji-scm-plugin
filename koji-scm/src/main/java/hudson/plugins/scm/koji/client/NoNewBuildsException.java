package hudson.plugins.scm.koji.client;

/**
 * Thrown when matching builds exist in Koji, but all of them have already been processed.
 */
public class NoNewBuildsException extends RuntimeException {

    public NoNewBuildsException(String message) {
        super(message);
    }

}
