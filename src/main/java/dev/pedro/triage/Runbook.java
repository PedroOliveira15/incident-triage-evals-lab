package dev.pedro.triage;

public enum Runbook {
    DB_POOL(Category.DATABASE, "Database connections exhausted or unavailable from the pool"),
    DB_LOCKS(Category.DATABASE, "Lock contention, blocking transactions or deadlocks"),
    QUEUE_BACKLOG(Category.MESSAGING, "Consumers falling behind, growing backlog or event lag"),
    DEAD_LETTER(Category.MESSAGING, "Failed messages exhausted retries or reached a dead-letter queue"),
    UPSTREAM_TIMEOUT(Category.DEPENDENCY, "An external service is slow or not responding in time"),
    RATE_LIMIT(Category.DEPENDENCY, "A provider is rejecting traffic due to its quota or rate limit"),
    BAD_RELEASE(Category.RELEASE, "Errors or regressions clearly tied to a new build or rollout"),
    CONFIG_DRIFT(Category.RELEASE, "Incorrect or missing configuration, settings or environment variables"),
    REVIEW(Category.REVIEW, "Insufficient, conflicting, resolved or out-of-scope evidence");

    public enum Category { DATABASE, MESSAGING, DEPENDENCY, RELEASE, REVIEW }

    private final Category category;
    private final String description;

    Runbook(Category category, String description) {
        this.category = category;
        this.description = description;
    }

    public Category category() {
        return category;
    }

    String description() {
        return description;
    }
}
