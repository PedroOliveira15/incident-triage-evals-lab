package dev.pedro.triage;

import java.util.Map;
import java.util.regex.Pattern;

final class RulesRouter implements TriageService.Router {
    private static final Map<Runbook, Pattern> SIGNALS = Map.of(
            Runbook.DB_POOL, signal("connection pool|hikari(?:cp|pool)?|too many connections|pool exhausted"),
            Runbook.DB_LOCKS, signal("deadlocks?|lock waits?|blocked transactions?|row locks?"),
            Runbook.QUEUE_BACKLOG, signal("consumer lag|queue depth|queue backlog|oldest message"),
            Runbook.DEAD_LETTER, signal("dlq|dead[- ]letter(?:ed)?|retries exhausted|poison message"),
            Runbook.UPSTREAM_TIMEOUT, signal("upstream timeout|read timed out|gateway timeout|504"),
            Runbook.RATE_LIMIT, signal("429|too many requests|rate limit(?:ed|ing)?|quota exceeded"),
            Runbook.BAD_RELEASE, signal("bad deploy|regression|after (?:the )?(?:deploy|rollout)|canary"),
            Runbook.CONFIG_DRIFT, signal("config(?:uration)? drift|missing (?:env|setting|variable)|wrong endpoint"));

    private static Pattern signal(String alternatives) {
        return Pattern.compile("\\b(?:" + alternatives + ")\\b", Pattern.CASE_INSENSITIVE);
    }

    @Override
    public Decision route(String summary) {
        Runbook match = Runbook.REVIEW;
        for (var entry : SIGNALS.entrySet()) {
            if (entry.getValue().matcher(summary).find()) {
                if (match != Runbook.REVIEW) {
                    return Decision.suggest(Runbook.REVIEW);
                }
                match = entry.getKey();
            }
        }
        return Decision.suggest(match);
    }
}
